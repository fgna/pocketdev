package de.fgna.pocketdev.project

import de.fgna.pocketdev.data.ProjectConfigCodec
import org.junit.Assert.*
import org.junit.Test

class Issue157RepositoryHostingTest {
    private val hosting = RepositoryHosting(
        forgejoUrl = "https://forgejo.example:8443/git",
        forgejoSshHost = "git.example", forgejoSshPort = 2222,
        defaultProvider = RepositoryProvider.FORGEJO,
    )
    private val github = ProjectConfig("example", "/srv/example", "test", "build", "owner/repo", id = "github")
    private val forgejo = github.copy(id = "forgejo", repositoryProvider = RepositoryProvider.FORGEJO, forgejoInstance = hosting.forgejoBase())

    @Test fun centralDefaultsAndProjectMigration() {
        assertEquals(RepositoryProvider.GITHUB, RepositoryHosting().newProjectProvider)
        assertEquals(RepositoryProvider.FORGEJO, hosting.newProjectProvider)
        assertEquals(RepositoryProvider.GITHUB, hosting.copy(forgejoUrl = "").newProjectProvider)
        assertEquals(listOf(github, forgejo), ProjectConfigCodec.decode(ProjectConfigCodec.encode(listOf(github, forgejo))))
        val legacy = ProjectConfigCodec.encode(listOf(github)).split('|').take(11).joinToString("|")
        assertEquals(github, ProjectConfigCodec.decode(legacy).single())
    }

    @Test fun importAndIssueRoutesAreBoundToProviderAndInstance() {
        assertEquals("owner/repo", hosting.parse(RepositoryProvider.FORGEJO, "https://forgejo.example:8443/git/owner/repo.git"))
        assertEquals("ssh://git@git.example:2222/owner/repo.git", hosting.cloneUrl(RepositoryProvider.FORGEJO, "owner/repo"))
        assertEquals("https://forgejo.example:8443/git/owner/repo/issues/new", hosting.issueUrl(forgejo))
        assertEquals("https://github.com/owner/repo/issues/new", hosting.issueUrl(github))
        assertThrows(IllegalArgumentException::class.java) { hosting.copy(forgejoUrl = "https://other.example").issueUrl(forgejo) }
        assertThrows(IllegalArgumentException::class.java) { hosting.parse(RepositoryProvider.FORGEJO, "https://github.com/owner/repo") }
        val command = RepositoryQuickImport.command("owner/repo", RepositoryProvider.FORGEJO, hosting)
        assertTrue(command.contains("POCKETDEV_IMPORT_CONFLICT"))
        assertTrue(command.contains("git clone 'ssh://git@git.example:2222/owner/repo.git'"))
        assertFalse(command.contains("github.com"))
        assertTrue(ProjectProvisioning.checkCommand(forgejo, hosting).contains("does not match the checkout origin"))
        assertEquals(GitHubQuickImport.command("owner/repo"), RepositoryQuickImport.command("owner/repo", RepositoryProvider.GITHUB, hosting))
    }

    @Test fun httpIsExplicitAndCertificateConfigurationIsScoped() {
        val http = hosting.copy(forgejoUrl = "http://192.168.1.2:3000", cloneOverWeb = true)
        assertFalse(http.forgejoConfigured)
        val allowed = http.copy(allowHttp = true)
        assertTrue(allowed.forgejoConfigured)
        assertEquals("http://192.168.1.2:3000/owner/repo.git", allowed.cloneUrl(RepositoryProvider.FORGEJO, "owner/repo"))
        val ca = hosting.copy(cloneOverWeb = true, forgejoCaPath = "/srv/forgejo-ca.pem")
        val cmd = ca.cloneCommand(RepositoryProvider.FORGEJO, "owner/repo", "'/srv/repo'")
        assertTrue(cmd.contains("http.https://forgejo.example:8443/git/.sslCAInfo=/srv/forgejo-ca.pem"))
        assertTrue(cmd.contains("sslVerify=true"))
        assertFalse(cmd.contains("sslVerify=false"))
        assertEquals("git pull", ca.commandEnvironment(github, "git pull"))
        assertTrue(ca.commandEnvironment(forgejo, "git pull").contains("/srv/forgejo-ca.pem"))
        assertFalse(ca.copy(forgejoCaPath = "relative.pem").forgejoConfigured)
        assertFalse(hosting.copy(forgejoUrl = "https://user:token@forgejo.example").forgejoConfigured)
    }
}
