package io.floci.sidecar.rcf;

import io.quarkus.test.junit.QuarkusIntegrationTest;

/**
 * The same tests, run against the packaged sidecar: under {@code -Dnative} that is the GraalVM executable, which is
 * where the forest library's native-image fitness is proven.
 */
@QuarkusIntegrationTest
class RcfSidecarIT extends RcfSidecarTest {
}
