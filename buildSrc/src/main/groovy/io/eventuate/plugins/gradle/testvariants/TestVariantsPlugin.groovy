package io.eventuate.plugins.gradle.testvariants

import groovy.transform.CompileStatic
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.junit.JUnitOptions
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions
import org.gradle.api.tasks.testing.testng.TestNGOptions

/**
 * Registers a Test task for each test variant, such as testMysqlBinlogKafkaDbId, in each subproject that takes part in it.
 * Applied to the root project, which declares the variants in its testVariants block.
 * A variant's tests run against the containers of the root dockerCompose configuration with its name, or its nearest ancestor's name.
 */
class TestVariantsPlugin implements Plugin<Project> {

    @Override
    void apply(Project project) {
        def declaration = project.extensions.create('testVariants', TestVariantsExtension)
        Map<String, ComposeContainerImages> composeImages = [:]

        project.subprojects { Project subproject ->
            subproject.plugins.withType(JavaPlugin) {
                def selection = subproject.extensions.create('testVariants', SubprojectTestVariantsExtension)
                subproject.afterEvaluate {
                    registerVariantTasks(subproject, declaration, selection, composeImages)
                }
            }
        }
    }

    private static void registerVariantTasks(Project project, TestVariantsExtension declaration, SubprojectTestVariantsExtension selection,
                                             Map<String, ComposeContainerImages> composeImages) {
        checkSelection(project, declaration, selection)

        def variables = declaration.variants.values().collectMany { it.environment.keySet() } as Set<String>
        def test = project.tasks.named(JavaPlugin.TEST_TASK_NAME, Test)
        def testSourceSet = project.extensions.getByType(SourceSetContainer).getByName(SourceSet.TEST_SOURCE_SET_NAME)

        declaration.variants.values().findAll { takesPartIn(selection, it) }.each { variant ->
            def images = composeConfigurationName(project.rootProject, variant)?.with { name ->
                composeImages.computeIfAbsent(name) { composeContainerImages(project.rootProject, name) }
            }
            project.tasks.register(taskName(variant), Test) { Test task ->
                task.group = 'verification'
                task.description = "Runs the tests for the ${variant.name} variant"
                task.testClassesDirs = testSourceSet.output.classesDirs
                task.classpath = testSourceSet.runtimeClasspath

                copyExecutionSettings(test.get(), task)
                setEnvironment(task, variables, variant)
                declareInputs(task, variant, images)

                selection.configurers.each { it.call(variant, task) }
            }
        }
    }

    private static void checkSelection(Project project, TestVariantsExtension declaration, SubprojectTestVariantsExtension selection) {
        (selection.optedIn + selection.optedOut).each { name ->
            if (!declaration.variants.containsKey(name))
                throw new GradleException("${project.path}: unknown test variant '$name'")
        }
        selection.optedIn.each { name ->
            if (!declaration.variants[name].optIn)
                throw new GradleException("${project.path}: test variant '$name' is not opt-in, so it can't be opted into")
        }
        selection.optedOut.each { name ->
            if (declaration.variants[name].optIn)
                throw new GradleException("${project.path}: test variant '$name' is opt-in, so it can't be opted out of")
        }
    }

    private static boolean takesPartIn(SubprojectTestVariantsExtension selection, TestVariant variant) {
        variant.optIn ? selection.optedIn.contains(variant.name) : !selection.optedOut.contains(variant.name)
    }

    static String taskName(TestVariant variant) {
        'test' + variant.name.capitalize()
    }

    // The dockerCompose configuration named after the variant or its nearest ancestor, or null if there is none
    private static String composeConfigurationName(Project root, TestVariant variant) {
        for (def v = variant; v != null; v = v.parent) {
            if (root.tasks.findByName("${v.name}ComposeUp"))
                return v.name
        }
        null
    }

    private static ComposeContainerImages composeContainerImages(Project root, String name) {
        def dockerCompose = root.extensions.getByName('dockerCompose')
        def settings = dockerCompose.nested(name)
        Map<String, String> environment = (dockerCompose.environment.get() + settings.environment.get())
                .collectEntries { variable, value -> [(variable): value.toString()] }
        List<File> composeFiles = settings.useComposeFiles.get().collect { root.file(it) }
        new ComposeContainerImages(root, name, composeFiles, environment, settings.projectName.getOrNull())
    }

    // The includes, excludes and onlyIf conditions are not copied: the subproject's testVariants block controls them
    private static void copyExecutionSettings(Test test, Test task) {
        def options = test.options
        if (options instanceof JUnitPlatformOptions)
            task.useJUnitPlatform { it.copyFrom(options) }
        else if (options instanceof TestNGOptions)
            task.useTestNG { it.copyFrom(options) }
        else if (options instanceof JUnitOptions)
            task.useJUnit { it.copyFrom(options) }

        copyForkEvery(test, task)
        task.maxParallelForks = test.maxParallelForks
        task.jvmArgs = test.jvmArgs
        task.minHeapSize = test.minHeapSize
        task.maxHeapSize = test.maxHeapSize
        task.systemProperties = new LinkedHashMap<>(test.systemProperties)
    }

    // Compiled statically so that it calls setForkEvery(long), not the deprecated setForkEvery(Long)
    @CompileStatic
    private static void copyForkEvery(Test test, Test task) {
        task.setForkEvery(test.getForkEvery())
    }

    // Removes every variable that any variant declares, so that one exported by the shell can't leak into a variant that doesn't declare it
    private static void setEnvironment(Test task, Set<String> variables, TestVariant variant) {
        def environment = new LinkedHashMap<String, Object>(task.environment)
        variables.each { environment.remove(it) }
        environment.putAll(variant.environment)
        task.environment = environment
    }

    // Gradle doesn't track a Test task's environment, and doesn't see the containers that the tests run against
    private static void declareInputs(Test task, TestVariant variant, ComposeContainerImages images) {
        variant.environment.each { name, value -> task.inputs.property("testVariant.env.$name", value) }
        variant.attributes.each { name, value -> task.inputs.property("testVariant.attr.$name", value) }

        if (images != null) {
            task.inputs.files(images.composeFiles)
                    .withPropertyName('testVariant.compose.files')
                    .withPathSensitivity(PathSensitivity.RELATIVE)
            task.inputs.property('testVariant.compose.environment', images.environment)
            // Evaluated just before the task runs, so Docker is queried only for the variant tasks that run, once their containers are started
            task.inputs.property('testVariant.compose.images', task.project.provider { images.get() })
        }

        // Images that tests start with Testcontainers are not inputs, so a variant whose tests can start a snapshot image is never reused
        task.outputs.upToDateWhen { !canStartSnapshotTestcontainersImages(task) }
        task.outputs.doNotCacheIf('its tests can start snapshot images with Testcontainers') { canStartSnapshotTestcontainersImages(task) }
    }

    private static boolean canStartSnapshotTestcontainersImages(Test task) {
        task.classpath.files.any { it.name ==~ /eventuate-.*-testcontainers-.*SNAPSHOT.*\.jar/ }
    }
}
