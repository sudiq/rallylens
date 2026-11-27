# Findings from the proof of concept

Test material: one 86 minute 1080p/30fps recording from a fixed phone camera on a public park court (both ends visible), plus short slices of recordings on a second, red hard court at different camera angles. All numbers below were measured and checked by eye on sampled frames. The footage itself is not in this repo.

## Court calibration: works with a manual confirm step
- Fully automatic line detection fails on a park court (mini-court markings, adjacent court, leaves, fence rails).
- Recipe that works: propose lines automatically, confirm four singles corners, net centre and centre service line on zoomed crops, fit a homography.
- Accuracy: about 15-25 cm at the near end, 0.5-1 m at the far end. A residual of about 0.5 m at the net posts comes from wide-lens distortion that a plain homography cannot remove.
- Product answer: ask the user to confirm corners at setup.

## Ball detection and tracking
- Classical computer vision fails: the ball is 8-14 px and blurred, and autumn leaves are ball-yellow and move in wind (30+ false candidates per frame in gusts). Three pipelines locked onto leaves.
- A general sports-ball detector (COCO) gives about 7% recall.
- A community tennis-ball YOLOv8 model finds balls in every frame, but its top pick is usually a static dead ball or a leaf. Its license is AGPL-3.0, so it is not usable in a shipped app without an enterprise license or a retrain.
- Static-spot filtering (positions that recur in more than 35% of frames) works and is automatic.
- Parabola fits and a strike-seeded beam search both fail when the candidate set is mostly leaves. Candidate quality, not the motion model, is the bottleneck.
- Own-trained ball/not-ball crop classifier (small 3-conv CNN on 40x40 crops, about 540 labeled crops): on a held-out park-court set, precision 0.85-0.91 and recall 0.61-0.77 at a threshold of 0.5. With it, the tracker puts a point on a real ball in about 22% of frames of a rally (32% with short gap fill). Per-shot coverage ranges from 0% to 45%.
- Generalisation: trained on one venue only, the classifier gets precision 0.32 on a second court with leaves. Adding labeled crops from that venue helps (precision 1.00 / recall 0.90 on an unseen slice of the same venue, close-range balls, optimistic). Expect a per-venue calibration step or a larger labeled set.
- Bounce detection from tracks: no result yet, tracks too sparse. Audio bounce-thud classification is untested.

## Pose and swing
- MediaPipe Pose (lite, CPU): full pose found in 13/16 sampled frames of the near player, correct skeleton in about 11/16. The far player (about 110 px tall) is unusable.
- Forehand/backhand from a single contact frame: 1 of 2 checkable frames correct. Needs a swing-window wrist trajectory.

## Rally and shot timing from audio
- Strike detection from the audio track gave match-wide rally and shot counts that were verified on samples. Per-point in/out calls are not possible yet (needs the ball tracker and bounce detection).

## Next
1. More labeled crops per venue, and a venue calibration flow.
2. Dense ball tracks over the court, then bounce detection.
3. Swing-window forehand/backhand classifier.
