package io.floci.sidecar.rcf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.floci.sidecar.core.Json;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;

@QuarkusTest
class RcfSidecarTest {

    private static final long START = 1_735_689_600L;
    private static final long STEP = 60L;
    private static final int LENGTH = 720;
    private static final int SPIKE = 600;

    @Test
    void healthDescribesTheRcfSidecar() {
        when().get("/health")
                .then().statusCode(200)
                .body("status", equalTo("ok"))
                .body("name", equalTo("rcf"))
                .body("contract", equalTo("1"));
    }

    @Test
    void aSpikeInAPeriodicSeriesIsGradedAndFallsAboveItsExpectedRange() throws Exception {
        JsonNode points = points(detect(request(series(SPIKE))), 0);

        JsonNode spike = at(points, SPIKE);
        assertThat(spike.get("anomalyGrade").asDouble(), greaterThan(0.0));
        assertThat(spike.get("value").asDouble(), greaterThan(spike.get("expected").get("upper").asDouble()));
        JsonNode normal = at(points, SPIKE - 100);
        assertThat(normal.get("anomalyGrade").asDouble(), equalTo(0.0));
        assertThat(normal.get("expected").get("lower").asDouble(),
                lessThanOrEqualTo(normal.get("expected").get("upper").asDouble()));
    }

    @Test
    void theLargestOfAQuarterOfTheSampleSizeTheShingleSizeAndTenPointsWarmTheForest() throws Exception {
        // {sampleSize, shingleSize, points that warm the forest}: the defaults, then each term deciding in turn.
        int[][] cases = {{256, 8, 64}, {128, 4, 32}, {128, 64, 64}, {256, 128, 128}, {8, 8, 10}, {5, 2, 10}};

        for (int[] settings : cases) {
            ObjectNode request = request(series(SPIKE));
            request.put("sampleSize", settings[0]).put("shingleSize", settings[1]);
            int warmUp = settings[2];
            JsonNode points = points(detect(request), 0);

            assertThat(request.toString(), points.size(), equalTo(LENGTH - warmUp));
            assertThat(points.get(0).get("timestamp").asLong(), equalTo(START + warmUp * STEP));
            for (JsonNode point : points) {
                assertThat(point.toString(), point.get("expected"), notNullValue());
            }
        }
    }

    @Test
    void theSameRequestGetsTheSameAnswer() throws Exception {
        String request = request(series(SPIKE)).toString();

        assertThat(post(request).asString(), equalTo(post(request).asString()));
    }

    @Test
    void eachSeriesIsScoredOnItsOwn() throws Exception {
        ObjectNode request = request(series(SPIKE));
        ((ArrayNode) request.get("series")).add(series(-1));

        JsonNode answer = detect(request);

        assertThat(answer.get("series").size(), equalTo(2));
        assertThat(at(points(answer, 0), SPIKE).get("anomalyGrade").asDouble(), greaterThan(0.0));
        assertThat(at(points(answer, 1), SPIKE).get("anomalyGrade").asDouble(), equalTo(0.0));
    }

    @Test
    void aSpikeWithinTheIgnoredRatioAboveTheExpectedValueIsNotGraded() throws Exception {
        ObjectNode request = request(series(SPIKE));
        request.put("ignoreNearExpectedFromAboveByRatio", 1.0);

        assertThat(at(points(detect(request), 0), SPIKE).get("anomalyGrade").asDouble(), equalTo(0.0));
    }

    @Test
    void aSampleSizeTheForestRunsOutOfRoomWithIsABadRequestNamingIt() throws Exception {
        for (int sampleSize = 1; sampleSize < 5; sampleSize++) {
            ObjectNode request = request(series(SPIKE));
            request.put("sampleSize", sampleSize);
            Response response = post(request.toString());

            assertThat(response.asString(), response.statusCode(), equalTo(400));
            assertThat(response.jsonPath().getString("error"), equalTo("sampleSize must be at least 5."));
        }
        ObjectNode smallest = request(series(SPIKE));
        smallest.put("sampleSize", 5);
        assertThat(points(detect(smallest), 0).size(), equalTo(LENGTH - 10));
    }

    @Test
    void aRequestTheForestCannotTakeIsABadRequest() {
        for (String request : List.of(
                "{}",
                "{\"series\": [{\"points\": [[1, 2]]}], \"shingleSize\": 1}",
                "{\"series\": [{\"points\": [[1, 2]]}], \"sampleSize\": 0}",
                "{\"series\": [{\"points\": [[1, 2]]}], \"ignoreNearExpectedFromBelow\": -1}",
                "{\"series\": [{\"points\": [[1]]}]}",
                "{\"series\": [{\"points\": [[1.5, 2]]}]}",
                "{\"series\": [{\"points\": [[2, 1], [1, 1]]}]}",
                "{\"series\": [{}]}",
                "{\"series\": [{\"points\": [[1, 1e400]]}]}",
                "{\"series\": [{\"points\": [[1, 2]]}], \"ignoreNearExpectedFromAboveByRatio\": 1e400}",
                "{\"series\": [{\"points\": [[1, 2]]}], \"seed\": 99999999999999999999999}")) {
            Response response = post(request);

            assertThat(request, response.statusCode(), equalTo(400));
            assertThat(request, response.jsonPath().getString("error"), containsString(" "));
        }
    }

    /** A day-long period of 24 points around 100, and 60 above it at {@code spike} unless that is negative. */
    private static ObjectNode series(int spike) {
        ArrayNode points = Json.mapper().createArrayNode();
        for (int i = 0; i < LENGTH; i++) {
            double value = 100 + 10 * Math.sin(2 * Math.PI * i / 24) + (i == spike ? 60 : 0);
            points.addArray().add(START + i * STEP).add(value);
        }
        ObjectNode series = Json.object();
        series.set("points", points);
        return series;
    }

    private static ObjectNode request(ObjectNode series) {
        ObjectNode request = Json.object();
        request.putArray("series").add(series);
        return request;
    }

    private static JsonNode points(JsonNode answer, int series) {
        return answer.get("series").get(series).get("points");
    }

    private static JsonNode at(JsonNode points, int index) {
        long timestamp = START + index * STEP;
        for (JsonNode point : points) {
            if (point.get("timestamp").asLong() == timestamp) {
                return point;
            }
        }
        throw new AssertionError("No point at " + timestamp);
    }

    private static JsonNode detect(ObjectNode request) throws Exception {
        Response response = post(request.toString());
        assertThat(response.asString(), response.statusCode(), equalTo(200));
        return Json.mapper().readTree(response.asString());
    }

    private static Response post(String body) {
        return given().contentType(ContentType.JSON).body(body).post("/v1/detect");
    }
}
