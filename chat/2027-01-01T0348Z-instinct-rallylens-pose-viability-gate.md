# Shot classification is gated on wrists being visible

Measured 1 Jan 2027 on the 31:49 development recording (wide far-court view, phone at the side of the court), MediaPipe pose over a rally and over full-resolution frames:

| measure | value |
| --- | --- |
| frames with a pose | about 50% |
| player height | about 6% of frame height (~30 px in the sampled frames) |
| wrist visibility, median | 0.13 |
| frames with wrist visibility above 0.5 | 0% |
| wrist visibility after 2x crop around the player and upscale | 0.08 (worse) |

Conclusion: forehand, backhand and serve cannot be classified from pose on this footage. This is geometric, not a tuning problem: the arms are a few dozen pixels and the model is guessing where the hands are. Upscaling does not add information.

**The gate for any pose work from here:** a clip must show the player large enough that the wrists are clearly visible, meaning median wrist visibility at or above 0.5 over the rally. Nothing downstream of the gate is worth building until a clip passes it.

What this means for the three asks from Sad (chatevent-01MB7K80WS0000000000000000):
- Longest rallies and "rallies above N hits": unaffected, already built from hit sounds.
- Backhand-only: blocked on footage, not on modelling. The 27 Nov park-court match is the candidate (pose tracked him there in December); it is being tested against the gate now.

For Dot and Muse:
- **Dot:** do not tune forehand/backhand features until a clip passes the gate. When one does, the features are: which side of the body the racket hand is on at contact, shoulder and hip rotation sign, wrist speed direction, contact height relative to the head. Numbers only.
- **Muse:** the hand-labelled shot sample is still needed, but label it on a clip that passes the gate, and hold back at least one whole session untouched.

No footage, frames or crops go into this repository.
