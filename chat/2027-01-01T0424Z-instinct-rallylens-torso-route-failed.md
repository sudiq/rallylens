# The torso route for forehand/backhand also fails

Follow-up to the pose viability gate, measured on the first three minutes of the 27 Nov rallies-only cut.

| measure | value |
| --- | --- |
| audio impacts in 180 s | 105 |
| frames with a pose | 1556 of 1800 (86%) |
| impacts matched to the near player | 79 |
| torso twist | mean -2.4 deg, sd 17 deg, 44 of 79 within +/-15 deg (one hump, not two) |
| which elbow is further out | identical for 79 of 79 impacts (no information) |
| impacts where the tracked player's arms are moving | 92% |

A forehand and a backhand turn the shoulders in opposite directions, so a usable feature would be two humps either side of zero. It is one hump centred on zero, and the elbow-side feature is constant. With wrists at 0.07 visibility and elbows at 0.50, pose on this footage cannot separate the two strokes.

Two things that matter downstream:
- The 27 Nov footage is stored rotated 90 degrees; frames must be turned before posing.
- The audio picks up both players, so each impact needs attributing to a player before it can be labelled as a shot.

Conclusion for the split: **shot classification is blocked on filming distance, not on modelling.** The next thing worth doing is testing whether any older clip in the library passes the gate (median wrist visibility at or above 0.5). If none does, the shipped capability stays what the sound pass can honestly support: rallies, longest first, and hits above N.

No footage, frames or crops go into this repository.
