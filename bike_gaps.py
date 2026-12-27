# Finds gaps in a city's bike network using OpenStreetMap data.
# Setup: pip install osmnx folium mapclassify matplotlib scipy
# View:  python -m http.server, then open http://localhost:8000/minneapolis_gaps.html

import re
from hashlib import sha1
from itertools import combinations
from math import dist

import geopandas as gpd
import networkx as nx
import osmnx as ox
import pandas as pd
from shapely import LineString, Point, Polygon, get_coordinates, shortest_line

PLACE = "Minneapolis, Minnesota, USA"
CITY = "minneapolis"  # goes in every script_id
OUTPUT = "minneapolis_gaps.html"
EXPORT = "minneapolis_gaps.geojson"
LANES = "minneapolis_lanes.geojson"

BUFFER = 20             # meters added around each lane, so nearby lanes join up
EDGE = 1000             # meters to look past the city limits
MIN_APART = 150         # meters between two separated connections on a painted street
MIN_END_PATH = 250      # meters long a separated path must be for a protection gap to end at it
MIN_DEAD_END = 150      # meters a route must run before its end counts as a dead end
MIN_DEAD_END_PATH = 250  # same, but for separated paths, which have more short stubs
MAX_BREAK = 210         # meters between two dead ends that are really one short break
MIN_ISLAND_MILES = 0.1  # ignore islands shorter than this, end to end
MAX_LINK_MILES = 0.6    # ignore missing links longer than this
MAX_ROUTE_METERS = 5000  # give up on street routes longer than this
METERS_PER_MILE = 1609.34

# 1. Download anything tagged as bike infrastructure
tags = {
    "highway": "cycleway",
    "bicycle": "designated",
    "cycleway": True,
    "cycleway:left": True,
    "cycleway:right": True,
    "cycleway:both": True,
}
city = ox.geocode_to_gdf(PLACE)
area = city.to_crs(city.estimate_utm_crs()).buffer(EDGE).to_crs(4326).union_all()
bikes = ox.features_from_polygon(area, tags)
bikes = bikes[bikes.geom_type == "LineString"].copy()

# 2. Sort into separated, painted or other
SIDES = ["cycleway", "cycleway:left", "cycleway:right", "cycleway:both"]
PATHS = ["path", "footway", "pedestrian", "track"]


def classify(row):
    sides = [row.get(s) for s in SIDES]
    if row.get("highway") == "cycleway" or "track" in sides:
        return "separated"
    if row.get("highway") in PATHS and row.get("bicycle") == "designated":
        return "separated"
    if "lane" in sides:
        return "painted"
    return "other"


bikes["kind"] = bikes.apply(classify, axis=1)
lanes = bikes[bikes["kind"] != "other"]
local = lanes.to_crs(lanes.estimate_utm_crs())  # meters, for measuring

city_shape = city.to_crs(local.crs).union_all()

inside = local.clip(city_shape)
miles = inside.length.groupby(inside["kind"]).sum() / METERS_PER_MILE
print("Miles by type")
print(miles.round(1).to_string())

# 3. Protection gaps: painted streets that meet separated paths in 2+ places
painted = local[local["kind"] == "painted"]
separated = local[(local["kind"] == "separated") & (local["cycleway"] != "crossing")]

streets = painted.dissolve("name")[["geometry"]].buffer(BUFFER).explode()
meets = streets.intersection(separated.buffer(BUFFER).union_all())
touches = meets.count_geometries()
apart = meets.minimum_bounding_radius() * 2

gaps = streets[(touches >= 2) & (apart > MIN_APART)]


# End each gap at the last path it meets, not where the paint runs out
whole = local[local["kind"] == "separated"].buffer(BUFFER).union_all()  # with road crossings, which join paths up
paths = gpd.GeoDataFrame(geometry=[whole], crs=local.crs).explode(ignore_index=True)
paths["meters"] = paths.minimum_bounding_radius() * 2 - 2 * BUFFER
separated_area = separated.buffer(BUFFER).union_all()


def spread(points):
    """Distance between the two points furthest apart, more or less."""
    return gpd.GeoSeries([points]).minimum_bounding_radius()[0] * 2


def trim(street):
    near = paths[paths.intersects(street)]
    meeting = separated_area.intersection(street)
    met = near[near["meters"] >= MIN_END_PATH].union_all().intersection(meeting)
    if met.is_empty or spread(met) <= MIN_APART:  # it doesn't meet enough long paths, so use them all
        met = meeting

    # Measure along the street's longest direction, then cut straight across it at both ends
    a, b, c = list(street.minimum_rotated_rectangle.exterior.coords)[:3]
    if dist(a, b) < dist(b, c):
        a, b = b, c
    x, y = (b[0] - a[0]) / dist(a, b), (b[1] - a[1]) / dist(a, b)
    along = [(px - a[0]) * x + (py - a[1]) * y for px, py in get_coordinates(met)]

    def corner(meters, side):
        return a[0] + x * meters - y * side, a[1] + y * meters + x * side

    first, last, wide = min(along), max(along), 50_000
    return street.intersection(Polygon([
        corner(first, -wide), corner(last, -wide), corner(last, wide), corner(first, wide)
    ]))


gaps = gaps.map(trim).set_crs(local.crs)
gaps = gaps[gaps.intersects(city_shape)].to_frame("geometry").reset_index()
gaps["miles"] = (gaps.minimum_bounding_radius() * 2 / METERS_PER_MILE).round(2)
print(f"\n{len(gaps)} protection gaps")
print(gaps.sort_values("miles", ascending=False)[["name", "miles"]].to_string(index=False))

# 4. Islands: parts of the network that don't touch each other
network = local.buffer(BUFFER).union_all()
islands = gpd.GeoDataFrame(geometry=list(network.geoms), crs=local.crs)
islands["miles"] = (islands.minimum_bounding_radius() * 2 - 2 * BUFFER) / METERS_PER_MILE
keep = islands[islands["miles"] >= MIN_ISLAND_MILES].geometry

# 5. Missing links: the shortest set of links that joins the islands
G = nx.Graph()
for i in keep.index:
    for j, dist in keep.distance(keep[i]).items():
        if i < j:
            G.add_edge(i, j, weight=dist)

pairs = list(nx.minimum_spanning_edges(G, data=False))
links = gpd.GeoDataFrame(
    geometry=[shortest_line(keep[i], keep[j]) for i, j in pairs], crs=local.crs
)
links["gap_miles"] = ((links.length + 2 * BUFFER) / METERS_PER_MILE).round(2)
links = links[(links["gap_miles"] <= MAX_LINK_MILES) & links.intersects(city_shape)]

# 6. Make each missing link follow real streets
ox.settings.bidirectional_network_types = ["bike"]  # ignore one-way streets
roads = ox.graph_from_polygon(
    area,
    network_type="bike",
    custom_filter=(  # includes sidewalks and crosswalks
        '["highway"]["area"!~"yes"]["access"!~"private"]["bicycle"!~"no"]'
        '["highway"!~"motor|steps|corridor|elevator|construction|proposed|abandoned|platform|raceway"]'
    ),
)
roads = ox.project_graph(roads, to_crs=local.crs)

# Only start and end routes at points that are on a bike lane
nodes = ox.graph_to_gdfs(roads, edges=False)[["geometry"]]
touching = nodes.sjoin(local[["geometry"]], predicate="dwithin", distance=1).index.unique()
nodes = nodes.loc[touching]


def street_route(i, j):
    """Shortest street route from anywhere on island i to anywhere on island j."""
    starts = set(nodes.index[nodes.within(keep[i])])
    ends = set(nodes.index[nodes.within(keep[j])])
    if len(starts) > len(ends):
        starts, ends = ends, starts
    if not starts:
        return None
    dists, paths = nx.multi_source_dijkstra(roads, starts, cutoff=MAX_ROUTE_METERS, weight="length")
    reached = ends & dists.keys()
    if not reached:
        return None
    path = paths[min(reached, key=dists.get)]
    return ox.routing.route_to_gdf(roads, path).union_all() if len(path) > 1 else None


routes = {n: street_route(*pairs[n]) for n in links.index}
links["routed"] = [routes[n] is not None for n in links.index]
links["geometry"] = [routes[n] or links.geometry[n] for n in links.index]
links["street_miles"] = (links.length / METERS_PER_MILE).round(2)
links["detour"] = (links["street_miles"] / links["gap_miles"]).round(1)

print(f"\n{len(links)} missing links")
print(links[["gap_miles", "street_miles", "detour", "routed"]].to_string())

spots = links.centroid.to_crs(4326)
for n in links.index[(links["detour"] >= 3) | ~links["routed"]]:
    print(f"Check {n}: https://www.openstreetmap.org/#map=18/{spots[n].y:.5f}/{spots[n].x:.5f}")

# 7. Label each missing link with what OSM says about the street under it
others = bikes[bikes["kind"] == "other"].to_crs(local.crs)


def osm_says(line):
    overlap = others.intersection(line.buffer(15)).length
    found = others[overlap > 40].reindex(columns=SIDES).stack().dropna().unique()
    return ", ".join(found) or "nothing"


def status(says):
    if says == "no":
        return "no bike lane"
    if set(says.split(", ")) <= {"no", "shared_lane"}:
        return "shared lane only"
    return "needs checking"


links["osm_says"] = links.geometry.apply(osm_says)
links["status"] = links["osm_says"].apply(status)
print("\nMissing links by type")
print(links["status"].value_counts().to_string())

# 8. Dead ends: spots where a decent-length bike route just stops
def one_way_out(point, radius):
    """True if the route at this point leaves the circle in exactly one direction."""
    circle = point.buffer(radius + 10)
    near = local.geometry.iloc[local.sindex.query(circle)]
    area = near.buffer(BUFFER).union_all().intersection(circle)
    connected = [p for p in getattr(area, "geoms", [area]) if p.distance(point) < 1]
    if not connected:
        return False
    exits = connected[0].difference(point.buffer(radius))
    return not exits.is_empty and exits.geom_type == "Polygon"


def lanes_nearby(point):
    circle = point.buffer(60)
    return local.geometry.iloc[local.sindex.query(circle)].intersection(circle).length.sum()


big = islands[islands["miles"] >= 0.2].geometry
ends = local.boundary.explode().drop_duplicates()
ends = ends[ends.within(city_shape)]
print("\nLane endpoints:", len(ends))
ends = ends[ends.apply(one_way_out, radius=50)]
print("Lane really stops:", len(ends))
ends = ends.clip(big)
print("On a route over 0.2 miles:", len(ends))
ends = ends[~ends.within(gaps.union_all())]
print("Not inside red:", len(ends))
ends = ends[ends.apply(one_way_out, radius=MIN_DEAD_END)]
is_path = local.loc[ends.index, "kind"] == "separated"
ends = ends[~is_path | ends.apply(one_way_out, radius=MIN_DEAD_END_PATH)]
print("Not a short stub:", len(ends))

# Where several are close together, keep the one furthest out
ends = ends.to_frame("geometry").reset_index(drop=True)
ends["nearby"] = [float(lanes_nearby(p)) for p in ends.geometry]
ends["nearby"] = ends["nearby"].astype(float)
groups = gpd.GeoDataFrame(geometry=[ends.buffer(30).union_all()], crs=local.crs).explode(ignore_index=True)
ends["group"] = ends.sjoin(groups)["index_right"]
dead_ends = ends.loc[ends.groupby("group")["nearby"].idxmin(), ["geometry"]]
print(f"\n{len(dead_ends)} dead ends")

# 9. Export every gap, with an ID, for the website
road_names = ox.graph_to_gdfs(roads, nodes=False)[["name", "geometry"]]
# Some streets have two names, in a different order each run. Sorting them keeps the results the same.
road_names["name"] = road_names["name"].map(lambda n: sorted(n) if isinstance(n, list) else n)
road_names = road_names.explode("name").dropna()
lane_names = local[["name", "geometry"]].dropna()


def street_name(shape, named):
    """Name of the street that runs along this shape the most, if any."""
    area = shape.buffer(15)
    near = named.iloc[named.sindex.query(area, predicate="intersects")]
    if near.empty:
        return None
    return near.intersection(area).length.groupby(near["name"]).sum().idxmax()


def nearest_street(point):
    """Closest named street within 150 m, for paths that have no name."""
    found = road_names.sindex.nearest(point, max_distance=150, return_all=False)[1]
    return road_names["name"].iloc[found[0]] if len(found) else None


# Words that vary between names for the same street, such as "West 44th" and "East 44th"
VARIES = {"North", "South", "East", "West", "Northeast", "Northwest", "Southeast", "Southwest",
          "Regional", "Trail", "Bikeway"}


def core(name):
    words = frozenset(name.split())
    return words - VARIES or words


road_cores = road_names["name"].map(core)


def cross_street(point, street):
    """Closest street to this point with a different name, within 150 m."""
    near = road_names.sindex.query(point.buffer(150), predicate="intersects")
    mine = core(street)
    other = [not (c <= mine or mine <= c) for c in road_cores.iloc[near]]
    found = road_names.iloc[near[other]]
    if found.empty:
        return None
    return found["name"].iloc[found.distance(point).argmin()].removesuffix(" Bikeway")


def cross_streets(row):
    """Where on its street a gap is: "Upton to Sheridan", or "near Upton"."""
    corners = [Point(c) for c in get_coordinates(row.geometry.convex_hull)]
    ends = max(((a, b) for a in corners for b in corners), key=lambda ab: ab[0].distance(ab[1]))
    names = [cross_street(p, row.street) for p in ends]
    names = list(dict.fromkeys(n for n in names if n))
    if not names:
        return None
    return " to ".join(names) if len(names) == 2 else f"near {names[0]}"


# Short breaks: a route stops, then carries on in the same direction along the same street
dead_ends["street"] = [street_name(g, lane_names) or nearest_street(g) for g in dead_ends.geometry]


def faces(a, b):
    """True if the route at a comes from the opposite direction to b, so b is straight ahead."""
    ending = local.geometry.iloc[local.sindex.query(a.buffer(1), predicate="intersects")]  # not other lanes nearby
    lane = ending.intersection(a.buffer(60)).union_all().centroid
    back, ahead = (lane.x - a.x, lane.y - a.y), (b.x - a.x, b.y - a.y)
    dot = back[0] * ahead[0] + back[1] * ahead[1]
    return dot < -0.8 * lane.distance(a) * b.distance(a)


found = []
for i, j in combinations(dead_ends.index, 2):
    a, b = dead_ends.geometry[i], dead_ends.geometry[j]
    if a.distance(b) <= MAX_BREAK and core(dead_ends["street"][i]) == core(dead_ends["street"][j]):
        if faces(a, b) and faces(b, a):
            # A missing link may already cover it, which leaves nothing to add
            linked = ((links.distance(a) < 30) & (links.distance(b) < 30)).any()
            found.append({"ends": (i, j), "street": min(dead_ends["street"][i], dead_ends["street"][j]),
                          "linked": linked, "geometry": LineString([a, b])})
breaks = gpd.GeoDataFrame(found, columns=["ends", "street", "linked", "geometry"], crs=local.crs)
breaks["miles"] = (breaks.length / METERS_PER_MILE).round(2)
print(f"\n{len(breaks)} short breaks")
print(breaks.assign(meters=breaks.length.round())[["street", "meters", "linked"]].to_string(index=False))
dead_ends = dead_ends.drop(index=breaks["ends"].explode().unique())
breaks = breaks[~breaks["linked"].astype(bool)]

# How stressful each street is to share with cars, from 1 (calm) to 4 (very stressful).
# A simple version of "Level of Traffic Stress". Sidewalks don't lower it: needing one is part of the problem.
# For each street type, smallest first: the speed (mph) and lanes to assume when OSM doesn't say
ROADS = {"living_street": (15, 1), "residential": (20, 2), "unclassified": (25, 2), "tertiary": (30, 2),
         "secondary": (30, 3), "primary": (35, 4), "trunk": (45, 4)}
SIZE = list(ROADS)


def as_list(value):
    return value if isinstance(value, list) else [value]


def road_type(highway):
    """The biggest type of road this is, or None if it's not for cars."""
    kinds = [h.removesuffix("_link") for h in as_list(highway)]
    return max((k for k in kinds if k in ROADS), key=SIZE.index, default=None)


def biggest(value):
    """The highest number in an OSM tag, such as 30 in "30 mph", or None."""
    found = [int(n) for v in as_list(value) if isinstance(v, str) for n in re.findall(r"\d+", v)[:1]]
    return max(found, default=None)


def road_stress(road):
    usual_mph, usual_lanes = ROADS[road.kind]
    mph = biggest(road.maxspeed) or usual_mph
    lanes = biggest(road.lanes) or usual_lanes
    if mph >= 35 or lanes >= 6 or (mph >= 30 and lanes >= 4):
        return 4
    if mph >= 30 or lanes >= 4 or SIZE.index(road.kind) >= SIZE.index("secondary"):
        return 3
    if SIZE.index(road.kind) >= SIZE.index("unclassified") or (mph > 20 and lanes >= 3):
        return 2
    return 1


car_roads = ox.graph_to_gdfs(roads, nodes=False)[["name", "highway", "maxspeed", "lanes", "geometry"]]
car_roads = car_roads.assign(kind=car_roads["highway"].map(road_type)).dropna(subset="kind")
car_roads["stress"] = car_roads.apply(road_stress, axis=1)
NEARBY = {"protection_gap": 0, "missing_link": 18, "short_break": 18, "dead_end": 45}  # meters from the gap to look for its street


def stress(row):
    """How stressful the worst fifth of a gap's street is, or None if there's no road there."""
    area = row.geometry.buffer(NEARBY[row.type])
    near = car_roads.iloc[car_roads.sindex.query(area, predicate="intersects")]
    near = near.assign(meters=near.intersection(area).length)
    own = near[near["name"].map(lambda name: row.street in as_list(name)).astype(bool) & (near["meters"] > 3)]
    if own.empty and row.type == "missing_link":
        own = near[near["meters"] > 25]
    if own.empty:
        return None
    meters = own.groupby("stress")["meters"].sum()
    return max(n for n in meters.index if meters.loc[n:].sum() >= meters.sum() / 5)


def script_id(row):
    """Same type, street and spot (to about 10 m) gives the same ID on every run."""
    spot = row.geometry.centroid
    key = f"{row.type}|{row.street}|{spot.x:.4f}|{spot.y:.4f}"
    return f"{CITY}-{sha1(key.encode()).hexdigest()[:10]}"


export = pd.concat([
    gaps.rename(columns={"name": "street"}).assign(type="protection_gap"),
    links.rename(columns={"street_miles": "miles"}).assign(
        type="missing_link", street=[street_name(g, road_names) for g in links.geometry]
    ),
    breaks.assign(type="short_break"),
    dead_ends.assign(type="dead_end"),
], ignore_index=True)[["type", "street", "miles", "status", "geometry"]]
export.insert(2, "cross_streets", export.apply(cross_streets, axis=1))
export["stress"] = export.apply(stress, axis=1).astype("Int64")
print("\nGaps by stress")
print(export["stress"].value_counts(dropna=False).sort_index().to_string())
export = export.to_crs(4326)
export.insert(0, "script_id", export.apply(script_id, axis=1))
export.insert(1, "city", CITY)
assert export["script_id"].is_unique
export.to_file(EXPORT, driver="GeoJSON")
print(f"\nSaved {len(export)} gaps to {EXPORT}")

# 10. Map
#    green = separated, turquoise = shared with walkers, orange = painted, red = protection gap
#    missing links: blue = no bike lane, purple = shared lane only, gray = needs checking
#    black line = short break, black dot = dead end
shared = (
    (lanes["kind"] == "separated")
    & (lanes["foot"] == "designated")
    & (lanes["segregated"] != "yes")
)
lanes = lanes.assign(type=lanes["kind"].mask(shared, "shared path"))

# Also save the lanes for the website, with fewer points to keep the file small
slim = lanes[["type"]].set_geometry(local.simplify(2)).to_crs(4326)
slim.to_file(LANES, driver="GeoJSON", COORDINATE_PRECISION=5)

m = lanes[["type", "name", "foot", "segregated", "geometry"]].explore(
    column="type",
    categories=["separated", "shared path", "painted"],
    cmap=["green", "darkturquoise", "orange"],
)
gaps.explore(m=m, color="red", style_kwds={"weight": 1})
links.explore(
    m=m,
    column="status",
    categories=["no bike lane", "shared lane only", "needs checking"],
    cmap=["blue", "purple", "gray"],
    legend=False,
    style_kwds={"weight": 5},
)
if len(breaks):
    breaks.drop(columns="ends").explore(m=m, color="black", style_kwds={"weight": 6})
if len(dead_ends):
    dead_ends.explore(m=m, color="black", marker_kwds={"radius": 5})
m.save(OUTPUT)
print(f"\nSaved {OUTPUT}")
