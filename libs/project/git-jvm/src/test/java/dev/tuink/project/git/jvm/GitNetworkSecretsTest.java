package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitNetworkSecretsTest {
    @ParameterizedTest @ValueSource(strings = {
        "https://[::1]/repo.git", "http://[2001:db8::1]:8080/repo.git", "ssh://git@[2001:db8::1]:2222/repo.git",
        "git://[::1]/repo.git", "git@[2001:db8::1]:group/repo.git", "file:///tmp/name::part.git",
        "https://example.invalid/group/name::part.git"
    })
    void doubleColonsInsideAnAddressAreNotRemoteHelperSyntax(String url) {
        assertDoesNotThrow(() -> GitNetworkSecrets.validateUrl(url, false));
    }

    @ParameterizedTest @ValueSource(strings = {
        "ext::sh -c command", "hg::https://example.invalid/repo", "file::/tmp/repo.git",
        "https://user:password@[::1]/repo.git", "https://[::1]/repo.git?token=secret", "https://[::1]/repo.git#secret",
        "ssh://[invalid::host]/repo.git", "git://[::1", "ftp://[::1]/repo.git", "-option", "\n"
    })
    void helpersCredentialsAndInvalidAddressesRemainRefused(String url) {
        assertThrows(IOException.class, () -> GitNetworkSecrets.validateUrl(url, false));
    }
}
