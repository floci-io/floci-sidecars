package io.floci.sidecar.rcf;

import com.amazon.randomcutforest.config.TransformMethod;
import com.amazon.randomcutforest.parkservices.ForecastDescriptor;
import com.amazon.randomcutforest.parkservices.RCFCaster;
import com.amazon.randomcutforest.parkservices.config.Calibration;
import com.amazon.randomcutforest.returntypes.RangeVector;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.floci.sidecar.core.Json;

/**
 * Scores time series with the library's forecasting thresholded forest ({@link RCFCaster}), one forest per series
 * built from the request's settings, its seed included (0 unless given), so the same request always gets the same
 * answer. Each point the forest scores gets its anomaly grade, 0 for a normal point up to 1, and its RCF score; once
 * the forest forecasts, a point also gets the range the forest expected for it, forecast one step before it arrived.
 */
final class SeriesDetector {

    static final int DEFAULT_SHINGLE_SIZE = 8;
    static final int DEFAULT_SAMPLE_SIZE = 256;
    /**
     * The smallest sample size the forest can keep a series in. Its point store starts at twice the sample size and
     * each resize grows it by a tenth, rounded down, which never grows a store of fewer than 10 points, so a smaller
     * sample size runs out of room partway through a series ({@code PointStore.add}: "out of space"). The caster's
     * builder offers no setting for the store's size.
     */
    static final int MIN_SAMPLE_SIZE = 5;
    static final long DEFAULT_SEED = 0L;

    private SeriesDetector() {
    }

    static ObjectNode detect(JsonNode request) {
        Settings settings = Settings.of(request);
        JsonNode series = request.get("series");
        if (series == null || !series.isArray()) {
            throw new IllegalArgumentException("series is required.");
        }
        ArrayNode scored = Json.mapper().createArrayNode();
        for (int i = 0; i < series.size(); i++) {
            scored.add(score(settings, Points.of(series.get(i), "series[" + i + "]")));
        }
        ObjectNode response = Json.object();
        response.set("series", scored);
        return response;
    }

    private static ObjectNode score(Settings settings, Points points) {
        RCFCaster forest = settings.forest();
        ArrayNode scored = Json.mapper().createArrayNode();
        RangeVector expected = null;
        for (int i = 0; i < points.size(); i++) {
            // The forest scores a point against what it held before the point arrived. It is ready once it has seen
            // the largest of a quarter of the sample size, the shingle size and the 10 points normalization starts at.
            boolean scoring = forest.getForest().isOutputReady();
            ForecastDescriptor result = forest.process(new double[] {points.value(i)}, points.timestamp(i));
            if (scoring) {
                ObjectNode point = scored.addObject()
                        .put("timestamp", points.timestamp(i))
                        .put("value", points.value(i))
                        .put("anomalyGrade", result.getAnomalyGrade())
                        .put("rcfScore", result.getRCFScore());
                if (expected != null) {
                    point.putObject("expected")
                            .put("value", expected.values[0])
                            .put("lower", expected.lower[0])
                            .put("upper", expected.upper[0]);
                }
            }
            // The caster forecasts the next point only once both its forest and its normalization are ready.
            expected = forest.getForest().isOutputReady() && forest.getPreprocessor().isOutputReady()
                    ? result.getTimedForecast().rangeVector : null;
        }
        ObjectNode series = Json.object();
        series.set("points", scored);
        return series;
    }

    /** The forest settings a request gives, each with the library's meaning. */
    private record Settings(int shingleSize, int sampleSize, long seed, Double fromAbove, Double fromBelow,
                            Double fromAboveByRatio, Double fromBelowByRatio) {

        static Settings of(JsonNode request) {
            int shingleSize = integer(request, "shingleSize", DEFAULT_SHINGLE_SIZE);
            if (shingleSize < 2) {
                // The caster forecasts from the shingle, which needs at least two points.
                throw new IllegalArgumentException("shingleSize must be at least 2.");
            }
            int sampleSize = integer(request, "sampleSize", DEFAULT_SAMPLE_SIZE);
            if (sampleSize < MIN_SAMPLE_SIZE) {
                throw new IllegalArgumentException("sampleSize must be at least " + MIN_SAMPLE_SIZE + ".");
            }
            JsonNode seed = request.get("seed");
            if (seed != null && (!seed.isIntegralNumber() || !seed.canConvertToLong())) {
                throw new IllegalArgumentException("seed must be a 64-bit integer.");
            }
            return new Settings(shingleSize, sampleSize, seed == null ? DEFAULT_SEED : seed.asLong(),
                    tolerance(request, "ignoreNearExpectedFromAbove"),
                    tolerance(request, "ignoreNearExpectedFromBelow"),
                    tolerance(request, "ignoreNearExpectedFromAboveByRatio"),
                    tolerance(request, "ignoreNearExpectedFromBelowByRatio"));
        }

        RCFCaster forest() {
            RCFCaster.Builder builder = RCFCaster.builder()
                    .dimensions(shingleSize)
                    .shingleSize(shingleSize)
                    .internalShinglingEnabled(true)
                    .sampleSize(sampleSize)
                    .randomSeed(seed)
                    .transformMethod(TransformMethod.NORMALIZE)
                    .forecastHorizon(1)
                    .calibration(Calibration.SIMPLE);
            if (fromAbove != null) {
                builder.ignoreNearExpectedFromAbove(new double[] {fromAbove});
            }
            if (fromBelow != null) {
                builder.ignoreNearExpectedFromBelow(new double[] {fromBelow});
            }
            if (fromAboveByRatio != null) {
                builder.ignoreNearExpectedFromAboveByRatio(new double[] {fromAboveByRatio});
            }
            if (fromBelowByRatio != null) {
                builder.ignoreNearExpectedFromBelowByRatio(new double[] {fromBelowByRatio});
            }
            return builder.build();
        }

        private static int integer(JsonNode request, String field, int fallback) {
            JsonNode value = request.get(field);
            if (value == null) {
                return fallback;
            }
            if (!value.isIntegralNumber() || !value.canConvertToInt()) {
                throw new IllegalArgumentException(field + " must be an integer.");
            }
            return value.asInt();
        }

        private static Double tolerance(JsonNode request, String field) {
            JsonNode value = request.get(field);
            if (value == null) {
                return null;
            }
            double tolerance = value.asDouble();
            if (!value.isNumber() || !Double.isFinite(tolerance) || tolerance < 0) {
                throw new IllegalArgumentException(field + " must be a finite number of at least 0.");
            }
            return tolerance;
        }
    }

    /** One series' points, in time order. */
    private record Points(long[] timestamps, double[] values) {

        static Points of(JsonNode series, String name) {
            JsonNode points = series == null ? null : series.get("points");
            if (points == null || !points.isArray()) {
                throw new IllegalArgumentException(name + ".points is required.");
            }
            long[] timestamps = new long[points.size()];
            double[] values = new double[points.size()];
            for (int i = 0; i < points.size(); i++) {
                JsonNode point = points.get(i);
                if (!point.isArray() || point.size() != 2 || !point.get(0).isIntegralNumber()
                        || !point.get(0).canConvertToLong() || !point.get(1).isNumber()
                        || !Double.isFinite(point.get(1).asDouble())) {
                    throw new IllegalArgumentException(name + ".points[" + i
                            + "] must be a [timestamp, value] pair: a 64-bit integer and a finite number.");
                }
                timestamps[i] = point.get(0).asLong();
                values[i] = point.get(1).asDouble();
                if (i > 0 && timestamps[i] <= timestamps[i - 1]) {
                    throw new IllegalArgumentException(name + ".points must be in increasing timestamp order.");
                }
            }
            return new Points(timestamps, values);
        }

        int size() {
            return values.length;
        }

        long timestamp(int i) {
            return timestamps[i];
        }

        double value(int i) {
            return values[i];
        }
    }
}
