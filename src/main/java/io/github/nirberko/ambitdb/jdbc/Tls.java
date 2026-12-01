package io.github.nirberko.ambitdb.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.sql.SQLException;
import java.util.Collection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** The TLS settings a connection uses: which certificates it trusts. */
final class Tls {
    private Tls() {}

    /**
     * Trusts the certificates in {@code caFile} (PEM), such as one made with
     * {@code ambitdb tls self-signed}; without a file, the certificates the Java runtime trusts.
     */
    static SSLContext context(String caFile) throws SQLException {
        try {
            if (caFile == null || caFile.isBlank()) {
                return SSLContext.getDefault();
            }
            Collection<? extends Certificate> certs;
            try (InputStream in = Files.newInputStream(Paths.get(caFile.trim()))) {
                certs = CertificateFactory.getInstance("X.509").generateCertificates(in);
            }
            if (certs.isEmpty()) {
                throw new SQLException(caFile + " holds no certificate", "08001");
            }
            KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
            trusted.load(null, null);
            int i = 0;
            for (Certificate c : certs) {
                trusted.setCertificateEntry("ambitdb-" + i++, c);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trusted);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            return ctx;
        } catch (IOException | GeneralSecurityException e) {
            throw new SQLException("cannot use tlsCaFile '" + caFile + "': " + e.getMessage(), "08001", e);
        }
    }
}
