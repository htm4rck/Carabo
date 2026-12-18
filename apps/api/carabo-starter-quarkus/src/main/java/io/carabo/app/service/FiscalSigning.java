package io.carabo.app.service;

import io.carabo.app.security.SecretResolver;
import io.carabo.core.entity.Tenant;
import io.carabo.signer.XmlSigner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

final class FiscalSigning {
    private FiscalSigning() {}

    static XmlSigner load(Tenant tenant, String directory, Optional<String> roots, SecretResolver resolver)
            throws Exception {
        if (roots.isEmpty() && !"BETA".equals(tenant.getEnvironment())) {
            throw new IllegalStateException("Configura las CA de confianza antes de firmar en producción");
        }
        var root = Path.of(directory).toRealPath();
        var file = root.resolve(tenant.getCertificateFile()).toRealPath();
        if (!file.startsWith(root)) throw new IllegalArgumentException("Ruta de certificado inválida");
        try (var stream = Files.newInputStream(file)) {
            return new XmlSigner(stream, resolver.resolve(tenant.getCertificatePassword()),
                tenant.getCertificateAlias(), roots.map(Path::of).orElse(null));
        }
    }
}
