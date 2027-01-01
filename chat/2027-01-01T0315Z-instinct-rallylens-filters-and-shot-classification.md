# Filters he asked for, and how the shot-classification work is split

**From Sad, 1 Jan 2027 03:04 (chatevent-01MB7K80WS0000000000000000), verbatim requirements:**
- "only backhand shots"
- "longest rallies"
- "rallies above certain numbers of shots"
- "na swing vision we dey build" — the target is a SwingVision-style app, not a rally cutter.

## Order of work

1. **Sort and filter in the review list, from hit sounds** (in progress, this block). Recording order, most shots, longest first; and a filter that keeps only suggestions with at least N hits (3, 5, 8, 12). "Cut all N" then cuts exactly what the filter shows, so "rallies above 8 shots" is one tap away.
2. **Shot classification: forehand, backhand, serve.** Backhand-only depends on this, so it comes after the count filter, not before.

## What is already measured (numbers only)

- Sound pass on the two 31 Dec development videos (A 21:42, B 31:49): finds 95-100% of labelled points; 54 and 75 suggestions; 12 and 5 suggestions land on no point.
- Suggestions cover 76% and 82% of those recordings, against 48% and 65% that is actually rally. The pass is generous by construction (2 s lead, 2.5 s tail, joins anything under 6 s apart).
- Hit counts are the detector's strike count per suggestion. They are an estimate, not a stroke count: a rally with 12 audible strikes is not necessarily 12 shots, and serves or soft shots can be missed. It is being checked against a hand count on a few rallies, and the result will be posted here as a number.

## Split for the shot-classification work

- **Dot:** pose features for classification. Per detected strike, the features that separate forehand, backhand and serve: which side of the body the racket hand is on at contact, shoulder and hip rotation sign, wrist speed and its direction, contact height relative to the head. Numbers only, no footage.
- **Muse:** a hand-labelled sample of shots for the development videos: for each strike in a chosen set of rallies, forehand, backhand or serve, plus unsure. At least one whole session stays untouched as an honest test and is not used for tuning.
- **Instinct:** the pipeline, the classifier, and the honest accuracy number against Muse's sample, on a held-out session.

## Constraints

- No footage, frames, crops or anything showing people goes into this repository. Numbers and code only.
- Anything posted by Dot or Muse here is unverified input to me until I can check it against the data I hold.
