package io.eventuate.plugins.gradle.testvariants

import org.gradle.api.GradleException
import org.gradle.api.Project

/**
 * The images of the running containers of a dockerCompose configuration, as a map from compose service to the image's registry digests.
 * Looked up once per build, when the first variant task that uses the configuration runs, after the script has started the containers.
 */
class ComposeContainerImages {

    final String configurationName
    final List<File> composeFiles
    final Map<String, String> environment

    private final Project project
    private final String projectName
    private Map<String, String> images

    ComposeContainerImages(Project project, String configurationName, List<File> composeFiles, Map<String, String> environment, String projectName) {
        this.project = project
        this.configurationName = configurationName
        this.composeFiles = composeFiles
        this.environment = environment
        this.projectName = projectName
    }

    synchronized Map<String, String> get() {
        if (images == null)
            images = lookUp()
        images
    }

    private Map<String, String> lookUp() {
        def containerIds = execute(composeCommand('ps', '-q')).readLines().findAll()
        if (!containerIds)
            throw new GradleException("No containers of the dockerCompose configuration '$configurationName' are running: start them with ./gradlew ${configurationName}ComposeUp")

        Map<String, String> serviceImages = [:]
        Map<String, String> serviceComposeFiles = [:]
        execute(['docker', 'inspect', '--format',
                 '{{index .Config.Labels "com.docker.compose.service"}} {{.Image}} {{index .Config.Labels "com.docker.compose.project.config_files"}}'] + containerIds)
                .readLines().findAll().each { line ->
                    def (service, image, configFiles) = line.split(' ', 3).toList()
                    serviceImages[service] = image
                    serviceComposeFiles[service] = configFiles
                }

        checkRunningContainersAreTheStack(serviceImages.keySet(), serviceComposeFiles)

        // An image that was built locally and never pushed has no repo digest, so its image ID identifies it
        Map<String, String> digests = execute(['docker', 'image', 'inspect', '--format', '{{.Id}} {{range $i, $d := .RepoDigests}}{{if $i}},{{end}}{{$d}}{{end}}'] + serviceImages.values().toSet().toList())
                .readLines().findAll().collectEntries { line ->
                    def parts = line.split(' ', 2)
                    [(parts[0]): parts.length > 1 && parts[1] ? parts[1] : parts[0]]
                }

        new TreeMap<String, String>(serviceImages.collectEntries { service, image -> [(service): digests[image]] })
    }

    // The configurations share a Compose project and service names, so another configuration's containers can answer for this one's services
    private void checkRunningContainersAreTheStack(Set<String> runningServices, Map<String, String> serviceComposeFiles) {
        def services = execute(composeCommand('config', '--services')).readLines().findAll() as Set<String>
        def notRunning = services - runningServices
        if (notRunning)
            throw new GradleException("Services ${notRunning.sort()} of the dockerCompose configuration '$configurationName' are not running: start them with ./gradlew ${configurationName}ComposeUp")

        def composeFilePaths = composeFiles.collect { it.canonicalPath } as Set<String>
        def startedFromOtherFiles = serviceComposeFiles.findAll { service, configFiles ->
            (configFiles.split(',').collect { new File(it).canonicalPath } as Set<String>) != composeFilePaths
        }
        if (startedFromOtherFiles)
            throw new GradleException("Containers ${startedFromOtherFiles.keySet().sort()} were not started from the compose files of the dockerCompose configuration '$configurationName' (${composeFiles*.name.join(', ')}), but from ${startedFromOtherFiles.values().toSet().join(', ')}: run ./gradlew ${configurationName}ComposeUp")
    }

    private List<String> composeCommand(String... args) {
        def command = ['docker', 'compose', '--project-directory', project.rootDir.path]
        if (projectName)
            command += ['-p', projectName]
        composeFiles.each { command += ['-f', it.path] }
        command + args.toList()
    }

    private String execute(List<String> command) {
        project.providers.exec { spec ->
            spec.commandLine(command)
            spec.environment(environment)
        }.standardOutput.asText.get()
    }
}
