package com.teamtask.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public final class JwtKeyMaterial {

    private static final Logger log = LoggerFactory.getLogger(JwtKeyMaterial.class);

    private final PrivateKey privateKey;
    private final PublicKey publicKey;

    private JwtKeyMaterial(PrivateKey privateKey, PublicKey publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    public PrivateKey privateKey() {
        return privateKey;
    }

    public PublicKey publicKey() {
        return publicKey;
    }

    public static JwtKeyMaterial load(JwtProperties properties) {
        return load(
                properties.isInMemory(),
                properties.isGenerateIfMissing(),
                properties.getPrivateKeyPath(),
                properties.getPublicKeyPath(),
                "JWT");
    }

    public static JwtKeyMaterial loadDelegation(JwtProperties properties) {
        return load(
                properties.isInMemory(),
                properties.isGenerateIfMissing(),
                properties.getDelegationPrivateKeyPath(),
                properties.getDelegationPublicKeyPath(),
                "delegation JWT");
    }

    private static JwtKeyMaterial load(
            boolean inMemory,
            boolean generateIfMissing,
            String privateKeyPath,
            String publicKeyPath,
            String label) {
        if (inMemory) {
            return generate();
        }
        Path privatePath = Path.of(privateKeyPath);
        Path publicPath = Path.of(publicKeyPath);
        try {
            if (Files.exists(privatePath) && Files.exists(publicPath)) {
                return new JwtKeyMaterial(readPrivate(privatePath), readPublic(publicPath));
            }
            if (!generateIfMissing) {
                throw new IllegalStateException(label + " key files are missing");
            }
            JwtKeyMaterial generated = generate();
            writePem(privatePath, "PRIVATE KEY", generated.privateKey.getEncoded());
            writePem(publicPath, "PUBLIC KEY", generated.publicKey.getEncoded());
            log.info("generated local {} key pair at {}", label, privatePath.toAbsolutePath().getParent());
            return generated;
        } catch (java.io.IOException | GeneralSecurityException ex) {
            throw new IllegalStateException("failed to load " + label + " keys", ex);
        }
    }

    private static JwtKeyMaterial generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048, new SecureRandom());
            KeyPair pair = generator.generateKeyPair();
            return new JwtKeyMaterial(pair.getPrivate(), pair.getPublic());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("failed to generate JWT keys", ex);
        }
    }

    private static void writePem(Path path, String label, byte[] der) throws java.io.IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        String body = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der);
        Files.writeString(path, "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n");
        path.toFile().setReadable(false, false);
        path.toFile().setReadable(true, true);
        path.toFile().setWritable(false, false);
        path.toFile().setWritable(true, true);
    }

    private static PrivateKey readPrivate(Path path) throws java.io.IOException, GeneralSecurityException {
        byte[] der = decodePem(Files.readString(path));
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static PublicKey readPublic(Path path) throws java.io.IOException, GeneralSecurityException {
        byte[] der = decodePem(Files.readString(path));
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
    }

    private static byte[] decodePem(String pem) {
        String base64 = pem.replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }
}
