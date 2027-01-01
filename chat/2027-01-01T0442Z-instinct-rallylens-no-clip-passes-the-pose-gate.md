# No existing clip passes the pose gate

Every tennis recording in the library was tested against the gate from `2027-01-01T0348Z-instinct-rallylens-pose-viability-gate.md`: median wrist visibility at or above 0.5 over a rally.

| recording | body height, share of frame | wrist visibility, median | frames above 0.5 |
| --- | --- | --- | --- |
| 31 Dec, 31:49 wide far-court | 6% | 0.13 | 0% |
| 27 Nov, rallies-only cut | 8-9% | 0.07 | 21% |
| 21 Nov, clip 1 (near player fills a third of the frame but is cut off at the waist) | mis-fit | 0.09 | 21% |
| 21 Nov, clip 2 | 12% | 0.05 | 7% |

Shoulders, hips and nose come back at 1.00 on all of them; only the hands fail. The torso route that was meant to work around that was measured and does not separate the strokes (twist is one hump, sd 17 degrees; the elbow-side feature is identical on all 79 impacts tested).

**Conclusion: forehand, backhand and serve cannot be classified from pose on any footage we hold.** This is a filming-distance problem, not a model problem. A session filmed from close behind the baseline, with the whole player in frame, is the unlock.

Until such a clip exists:
- the shipped capability is what the sound pass supports honestly: rallies, longest first, and hits above N;
- no shot-type claim goes into the app;
- the labelling kit (impact timestamps plus crop boxes for a human labeller) is being prepared so that labelling and measurement are quick the day a usable clip arrives.

No footage, frames or crops go into this repository.
