# How the gaps are found

`bike_gaps.py` uses OpenStreetMap data through OSMnx, looking 1 km past the city limits. It only reports gaps that touch the city.

## Kinds of lane
- **Separated:** trails and protected lanes, grouped together. The U of M Transitway counts too.
- **Shared path:** a separated path shared with people walking (`foot=designated`, and `segregated` isn't `yes`).
  It has its own color on the map, but counts as separated when finding gaps.
- **Painted:** `lane` tags.
- Everything else doesn't count as a bike lane.

## Kinds of gap
**Protection gap:** a painted street that meets separated paths in at least two places, over 150 m apart. Long ones aren't split up.
It ends at the last path it meets that's at least 250 m long, not where the paint runs out. If it doesn't meet enough paths that long,
shorter ones count too. Beyond that, the painted lane can still have a dead end.

**Missing link:** a route along real streets, up to 0.6 miles, that joins two separate parts of the network.
Parts under 0.1 miles end to end are ignored. Each one says if the street has no bike lane, a shared lane only, or needs checking.

**Short break:** two dead ends on the same street, up to 210 m apart, that face each other.
It replaces both dead ends. If a missing link already joins them, that's used instead.

**Dead end:** a route over 0.2 miles whose end is more than 150 m past its last crossing, and isn't inside a protection gap.
Separated paths have more short stubs, so they also have to pass at 250 m. Using 250 m for painted lanes removes real dead ends.

## How stressful each gap is
Each gap's street is rated from 1 (calm) to 4 (very stressful), and the site lists the most stressful first.
It's a simple version of Level of Traffic Stress, which bike planners use:

| Rating | Any of these |
|---|---|
| 4 | 35 mph or more; 6 or more lanes; 30 mph with 4 or more lanes |
| 3 | 30 mph; 4 or more lanes; a main road |
| 2 | A road between a side street and a main road; over 20 mph with 3 lanes |
| 1 | Everything else |

- Long gaps are rated by the most stressful fifth of their street.
- Where OpenStreetMap has no speed limit or lane count, it assumes a typical one for that kind of street.
- Sidewalks don't lower the rating. If riders need one, that's part of the problem.
- It doesn't count painted lanes, or how hard it is to cross other streets.
- Gaps with no road beside them aren't rated.
- On the site, color shows the rating and shape shows the type of gap: bands for protection gaps, dashes for missing links,
  short bars for short breaks and dots for dead ends.
- Riders can see the rating before they answer, so it may sway how they say a gap affects them.

## Places used to check the rules
| Place | Expected |
|---|---|
| Washington Ave SE, bridge path to Oak St | Protection gap |
| 25th Ave SE, by the transitway | Short missing link along the street, not through the rail yard |
| W 46th St and Osseo Rd | Dead ends on painted lanes |
| Grand Ave S, Lake to 31st | Shared path, no dead ends |
| Midtown Greenway | Separated |
| Cedar Ave S, 40th to 42nd | Not a missing link |
| 42nd Ave N, Upton to Sheridan | A short break. It isn't a missing link, because both ends already connect another way |
| E 46th St over I-35W | A short break |
| Glenwood Ave | A protection gap that stops at Theodore Wirth Park's paths, not at the tiny path further west |
| Riverside Ave | A short protection gap near 20th Ave S. The rest only leads to another painted lane |
| South 4th St, near 21st Ave S | Two dead ends, not a short break: they're side by side, not facing |

# Keeping gaps the same between runs
The map data changes, so each new run has to be matched to the gaps already in the database. That way links and riders' answers stay with
the right gap. It tries the same ID first, then the same type and street in an overlapping place. Then:

- **Split:** the longest piece keeps the answers.
- **Merged:** the longest old gap is kept, and the others go inactive.
- **Gone:** it's marked inactive, never deleted, and gets its answers back if it returns.
- **Changed type:** it counts as a new gap, and a person checks if the old answers still matter.
- **Street name changed:** it's kept, and a person checks it.

To test this, the script was rerun with slightly different settings, and with 2% of bike lanes removed. At least 97% of gaps matched cleanly.

# Riders' answers
- Each question is worded so that "yes" always means the gap is real.
- There are no accounts. A random cookie allows one answer per gap, and it's stored scrambled, so answers to different gaps can't be linked to one person.
- Counts and other people's comments only show after answering, so they don't sway anyone.
- Answers never remove a gap by themselves. A person decides.

# Open questions
- Do these rules work in other cities?
- Will riders leave enough feedback?
