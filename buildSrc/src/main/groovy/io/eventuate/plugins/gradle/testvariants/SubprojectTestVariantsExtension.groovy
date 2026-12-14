package io.eventuate.plugins.gradle.testvariants

/**
 * A subproject's {@code testVariants} block: which variants it takes part in, and which of its tests each one runs.
 */
class SubprojectTestVariantsExtension {

    final Set<String> optedIn = new LinkedHashSet<>()
    final Set<String> optedOut = new LinkedHashSet<>()
    final List<Closure> configurers = []

    void optIn(String... variants) {
        optedIn.addAll(variants)
    }

    void optOut(String... variants) {
        optedOut.addAll(variants)
    }

    /**
     * Calls the closure with each variant that the subproject takes part in, and that variant's test task.
     */
    void configureEach(Closure configurer) {
        configurers << configurer
    }
}
