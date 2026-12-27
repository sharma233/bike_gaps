// The map. htmx handles the list and the panel; this keeps the map in step with them.
// Gaps are colored by how stressful their street is, and gray if it isn't rated. Keep in step with site.css
const STRESS = ["match", ["get", "stress"], 4, "#6b0a2c", 3, "#c81e4f", 2, "#ec7391", 1, "#f5b5c3", "#6b7280"];
const WORST_ON_TOP = ["coalesce", ["get", "stress"], 0];
// Existing lanes, muted so the gaps stand out. Keep in step with .line in site.css
const LANES = ["match", ["get", "type"], "separated", "#6fae87", "shared path", "#6db9bd", "#dfb56c"];

const map = new maplibregl.Map({
  container: "map",
  style: "https://tiles.openfreemap.org/styles/positron",
  bounds: [[-93.33, 44.89], [-93.19, 45.052]],
});
map.addControl(new maplibregl.NavigationControl({ showCompass: false }));

const panel = document.getElementById("panel");
const layers = ["protection_gap", "missing_link", "short_break", "dead_end"];
const loaded = fetch("/gaps.geojson").then((r) => r.json());
let selected = null;
let openedFrom = null;  // the list row that opened the panel
let zoomNext = null;  // gap to zoom to once its panel is showing

map.on("load", async () => {
  map.addSource("lanes", { type: "geojson", data: "/lanes.geojson" });
  map.addLayer({
    id: "lanes", type: "line", source: "lanes",
    paint: { "line-color": LANES, "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1, 16, 3.5] },
  });

  map.addSource("gaps", { type: "geojson", data: await loaded, promoteId: "id" });
  const only = (type) => ["==", ["get", "type"], type];
  const picked = (yes, no) => ["case", ["boolean", ["feature-state", "picked"], false], yes, no];

  map.addLayer({
    id: "protection_gap", type: "fill", source: "gaps", filter: only("protection_gap"),
    layout: { "fill-sort-key": WORST_ON_TOP },
    paint: { "fill-color": STRESS, "fill-opacity": picked(0.7, 0.55) },
  });
  map.addLayer({
    id: "protection_gap_edge", type: "line", source: "gaps", filter: only("protection_gap"),
    layout: { "line-sort-key": WORST_ON_TOP },
    paint: { "line-color": STRESS, "line-width": picked(4, 2) },
  });
  map.addLayer({
    id: "missing_link", type: "line", source: "gaps", filter: only("missing_link"),
    layout: { "line-sort-key": WORST_ON_TOP },
    paint: { "line-color": STRESS, "line-width": picked(10, 6), "line-dasharray": [1, 0.4] },
  });
  map.addLayer({
    id: "short_break", type: "line", source: "gaps", filter: only("short_break"),
    layout: { "line-cap": "round", "line-sort-key": WORST_ON_TOP },
    paint: { "line-color": STRESS, "line-width": picked(10, 6) },
  });
  map.addLayer({
    id: "dead_end", type: "circle", source: "gaps", filter: only("dead_end"),
    layout: { "circle-sort-key": WORST_ON_TOP },
    paint: {
      "circle-color": STRESS, "circle-radius": picked(9, 5),
      "circle-stroke-color": "#fff", "circle-stroke-width": 1.5,
    },
  });

  for (const layer of layers) {
    map.on("mouseenter", layer, () => (map.getCanvas().style.cursor = "pointer"));
    map.on("mouseleave", layer, () => (map.getCanvas().style.cursor = ""));
  }
  map.on("click", (e) => {
    const [hit] = map.queryRenderedFeatures(e.point, { layers: [...layers].reverse() });
    if (!hit) return;
    htmx.ajax("GET", `/panel/${hit.properties.id}`, "#panel");
    pick(hit.properties.id);
  });
  show(document.querySelector("[data-filter][aria-pressed=true]").dataset.filter);
  // Someone followed a link to one gap
  if (panel.dataset.open && !selected) {
    pick(Number(panel.dataset.open));
    zoomTo(selected);
  }
});

function show(type) {
  for (const layer of [...layers, "protection_gap_edge"]) {
    if (!map.getLayer(layer)) return;
    map.setLayoutProperty(layer, "visibility", !type || layer.startsWith(type) ? "visible" : "none");
  }
}

function pick(id) {
  if (!map.getSource("gaps")) return;
  if (selected) map.setFeatureState({ source: "gaps", id: selected }, { picked: false });
  if (id) map.setFeatureState({ source: "gaps", id }, { picked: true });
  selected = id;
}

function closePanel() {
  pick(null);
  panel.replaceChildren();
  history.replaceState(null, "", "/");
}

async function zoomTo(id) {
  const gap = (await loaded).features.find((f) => f.properties.id === id);
  const bounds = new maplibregl.LngLatBounds();
  // A gap that's gone isn't on the map, so the panel says where it was
  const gone = panel.querySelector("[data-bounds]");
  const add = (c) => (typeof c[0] === "number" ? bounds.extend(c) : c.forEach(add));
  if (gap) add(gap.geometry.coordinates);
  else if (gone) {
    const [west, south, east, north] = gone.dataset.bounds.match(/-?[\d.]+/g).map(Number);
    add([[west, south], [east, north]]);
  } else return;
  // Leave room for the map credit at the bottom and, on wide screens, the panel on the left
  const left = phone.matches ? 40 : 340;
  map.fitBounds(bounds, { padding: { top: 40, bottom: 60, left, right: 40 }, maxZoom: 16 });
}

const phone = matchMedia("(max-width: 799px)");

panel.addEventListener("htmx:afterSwap", (e) => {
  if (e.detail.target !== panel) return;  // just an answer, not a new gap
  if (zoomNext) zoomTo(zoomNext);
  zoomNext = null;
  // On phones the panel is above the list, so bring it into view just under the map
  if (phone.matches) {
    scrollBy(0, panel.getBoundingClientRect().top - map.getContainer().offsetHeight);
  }
});

document.addEventListener("click", (e) => {
  const row = e.target.closest("[data-gap]");
  const filter = e.target.closest("[data-filter]");
  if (row && !panel.contains(row)) openedFrom = row;
  if (row) { zoomNext = Number(row.dataset.gap); pick(zoomNext); }
  if (filter) { show(filter.dataset.filter); closePanel(); }
  if (e.target.closest(".close")) {
    closePanel();
    // Go back to the same place in the list
    if (phone.matches && openedFrom?.isConnected) openedFrom.scrollIntoView({ block: "center" });
    openedFrom = null;
  }
});

// htmx ignores errors, so say when a tap didn't work
const problem = document.getElementById("problem");
let hideProblem;
function showProblem(text) {
  problem.textContent = text;
  clearTimeout(hideProblem);
  hideProblem = setTimeout(() => (problem.textContent = ""), 6000);
}
document.addEventListener("htmx:responseError", ({ detail: { xhr } }) =>
  showProblem(xhr.status === 429 ? xhr.responseText : "That didn’t work. Please reload the page and try again."));
document.addEventListener("htmx:sendError", () => showProblem("We couldn’t reach the site. Check your connection."));
