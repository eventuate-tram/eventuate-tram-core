package io.eventuate.plugins.gradle.testvariants

import org.gradle.api.GradleException

/**
 * The root project's {@code testVariants} block: the repository's variants.
 */
class TestVariantsExtension {

    final Map<String, TestVariant> variants = new LinkedHashMap<>()

    private final Set<String> attributeNames = []

    void variant(String name, Closure configuration) {
        declare(name, null, configuration)
    }

    // Not private: a closure can't call a private method of a class that Gradle subclasses, as it does for extensions
    protected void declare(String name, TestVariant parent, Closure configuration) {
        if (variants.containsKey(name))
            throw new GradleException("Test variant '$name' is declared more than once")
        def variant = new TestVariant(name, attributeNames)
        if (parent != null)
            variant.inheritFrom(parent)
        configuration.delegate = variant
        configuration.resolveStrategy = Closure.DELEGATE_FIRST
        configuration.call()
        variants[name] = variant
        variant.nestedVariants.each { suffix, nestedConfiguration ->
            declare(name + suffix.capitalize(), variant, nestedConfiguration)
        }
    }
}
