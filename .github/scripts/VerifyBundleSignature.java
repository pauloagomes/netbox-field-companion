import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.jar.JarFile;

class VerifyBundleSignature {
    public static void main(String[] args) throws Exception {
        try {
            verify(Path.of(args[0]), args[1]);
        } catch (SecurityException error) {
            System.err.println("::error::" + error.getMessage());
            System.exit(1);
        }
    }

    private static void verify(Path bundle, String expectedFingerprint) throws Exception {
        var sha256 = MessageDigest.getInstance("SHA-256");
        var names = new HashSet<String>();
        boolean hasPayload = false;
        try (var jar = new JarFile(bundle.toFile(), true)) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                var name = entry.getName();
                if (!names.add(name)) {
                    throw new SecurityException("The AAB contains a duplicate entry.");
                }
                if (entry.isDirectory() || isSignatureMetadata(name)) {
                    continue;
                }
                hasPayload = true;
                // Reading the whole entry verifies its digest and makes its signers available.
                try (var input = jar.getInputStream(entry)) {
                    input.transferTo(OutputStream.nullOutputStream());
                }
                var signers = entry.getCodeSigners();
                if (signers == null || signers.length != 1) {
                    throw new SecurityException("Every AAB payload entry must have exactly one signer.");
                }
                var certificate = signers[0].getSignerCertPath().getCertificates().get(0);
                var fingerprint = HexFormat.of().formatHex(sha256.digest(certificate.getEncoded()));
                if (!fingerprint.equals(expectedFingerprint)) {
                    throw new SecurityException("The AAB signer must match FC_RELEASE_CERT_SHA256.");
                }
            }
        }
        if (!hasPayload) {
            throw new SecurityException("The AAB contains no signed payload.");
        }
    }

    private static boolean isSignatureMetadata(String name) {
        var upper = name.toUpperCase(Locale.ROOT);
        // Only the JAR signature files at the top of META-INF are exempt.
        return upper.matches("META-INF/(MANIFEST\\.MF|[^/]+\\.(SF|RSA|DSA|EC))");
    }
}
