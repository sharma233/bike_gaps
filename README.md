# Bike Lane Network Gaps

Finds the places where Minneapolis's bike network lets riders down, shows them on a map, and asks riders if they're real.

![A map of Minneapolis with its bike network gaps colored by how stressful each street is, beside a list with the worst first](docs/screenshot.png)

It looks for three kinds of gap:
- **Protection gaps:** separated paths meet a street, but along it there's only a painted lane.
- **Missing links:** a short stretch of street would join two separate parts of the network.
- **Short breaks:** a bike lane stops, then carries on further along the same street.
- **Dead ends:** a bike route stops without connecting to another one.

The gaps come from OpenStreetMap data and a set of rules, so some will be wrong. That's what the riders' answers are for.
Minneapolis is the pilot, and the site isn't public yet.

## How it works
```
Python script -> GeoJSON -> import -> SQLite -> Clojure server -> htmx pages + MapLibre map
```
- `bike_gaps.py` downloads the streets and finds the gaps, using OSMnx and GeoPandas.
- `site/` is the website. Riders can answer and comment without an account, and comments are checked before they show.

## Run it
You need Python 3 and [Clojure](https://clojure.org/guides/install_clojure).

Find the gaps:
```
python3 -m venv .venv && source .venv/bin/activate
pip install osmnx folium mapclassify matplotlib scipy
python bike_gaps.py
```

Load them, then start the site at http://localhost:3000:
```
cd site
clojure -M:import save
clojure -M:run
```

Run the site's tests with `clojure -M:test`. `compose.yaml` runs it on a server with Docker, using the settings in `.env.example`.

The rules for finding gaps, and the reasons behind them, are in [docs/how-it-works.md](docs/how-it-works.md).

## Contributing
Ideas, fixes and corrections are welcome: open an issue or a pull request. If a lane is wrong or missing on the map,
the best fix is in [OpenStreetMap](https://www.openstreetmap.org) itself, and it'll show up here after the next update.

## License
The code is under the [MIT license](LICENSE). htmx and MapLibre, in `site/resources/public/vendor`, have their own licenses there.

Map data is © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), under the Open Database License.
That includes the gaps and lanes this makes from it. The background map is from [OpenFreeMap](https://openfreemap.org).
