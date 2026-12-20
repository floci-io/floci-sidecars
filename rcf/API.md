# Random Cut Forest sidecar API

Image `floci/floci-sidecar-rcf`, default port `8182`, contract v1 (see
[docs/contract.md](../docs/contract.md)). The endpoint is `POST` with a JSON body and answers JSON. A
rejected request is `400 {"error": "..."}`; an unexpected failure is `500`.

The sidecar is stateless. Each request carries whole series, and each series is scored by a forest
built for the call and trained on that series alone, with a fixed seed: the same request always gets
the same answer, and nothing is kept between calls.

AWS's [Random Cut Forest library](https://github.com/aws/random-cut-forest-by-aws) 4.4.0 is used: its
forecasting thresholded forest (`RCFCaster`), with 50 trees, input normalization and a one-step
forecast. Every setting below keeps the library's name and meaning.

## `GET /health`

```json
{"status": "ok", "name": "rcf", "version": "0.1.0", "contract": "1"}
```

## `POST /v1/detect`

Scores every point of one or more series.

```json
{
  "series": [
    {"points": [[1735689600, 100.0], [1735689660, 102.6], [1735689720, 105.0]]}
  ],
  "shingleSize": 8,
  "sampleSize": 256,
  "seed": 0,
  "ignoreNearExpectedFromAbove": 5,
  "ignoreNearExpectedFromBelowByRatio": 0.1
}
```

| Field | Required | Meaning |
|---|---|---|
| `series` | yes | The series to score, each `{"points": [[timestamp, value], ...]}`. A timestamp is a 64-bit integer in any unit, increasing strictly within a series; a value is a finite number. |
| `shingleSize` | no, `8` | How many consecutive points the forest reads as one; at least `2`. |
| `sampleSize` | no, `256` | Points each tree keeps; at least `5`. The library's point store starts at twice the sample size and grows by a tenth at a time, rounded down, so below `5` it can run out of room partway through a series. |
| `seed` | no, `0` | The forest's random seed, a 64-bit integer. |
| `ignoreNearExpectedFromAbove`, `ignoreNearExpectedFromBelow` | no | A point at most this far above (below) the value the forest expected is not graded as an anomaly; a finite number of at least `0`. |
| `ignoreNearExpectedFromAboveByRatio`, `ignoreNearExpectedFromBelowByRatio` | no | The same, as a ratio of the expected value; a finite number of at least `0`. |

The answer has one entry per request series, in the same order:

```json
{
  "series": [
    {"points": [
      {"timestamp": 1735725600, "value": 160.0, "anomalyGrade": 1.0, "rcfScore": 3.0574583752657953,
       "expected": {"value": 100.003746, "lower": 99.94966, "upper": 100.09804}}
    ]}
  ]
}
```

- `anomalyGrade` is the library's grade: `0` for a normal point, up to `1`.
- `rcfScore` is the forest's raw anomaly score for the point.
- `expected` is the value the forest forecast for this point one step before it arrived, with the
  range it expected the value to fall in. It is left out only when the forest had no forecast.

The first points of a series train the forest and are not in the answer: as many as the largest of
`sampleSize / 4` (rounded down), `shingleSize` and `10`. A quarter of the sample size is the library's
default for how many points the forest takes before it answers, the trees take their first point once
a whole shingle has arrived, and the input's normalization starts after 10 points. With the defaults
that is 64 points; with `sampleSize` 128 and `shingleSize` 64 it is 64; with `sampleSize` 8 it is 10.
A series that short answers an empty `points`.

The sidecar checks only lower bounds on `shingleSize` and `sampleSize`, the ones the library needs. A
forest's memory grows with both, so the caller keeps them to the sizes it actually needs.

The example answer is the spike in a series that follows a 24-point sine wave around 100, with one
point 60 above it. Every other point of that series is graded `0`.
