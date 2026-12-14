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

        Map<String, String> serviceImages = execute(['docker', 'inspect', '--format', '{{index .Config.Labels "com.docker.compose.service"}} {{.Image}}'] + containerIds)
                .readLines().findAll().collectEntries { line ->
                    def (service, image) = line.split(' ')
                    [(service): image]
                }

        // An image that was built locally and never pushed has no repo digest, so its image ID identifies it
        Map<String, String> digests = execute(['docker', 'image', 'inspect', '--format', '{{.Id}} {{range $i, $d := .RepoDigests}}{{if $i}},{{end}}{{$d}}{{end}}'] + serviceImages.values().toSet().toList())
                .readLines().findAll().collectEntries { line ->
                    def parts = line.split(' ', 2)
                    [(parts[0]): parts.length > 1 && parts[1] ? parts[1] : parts[0]]
                }

        new TreeMap<String, String>(serviceImages.collectEntries { service, image -> [(service): digests[image]] })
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
