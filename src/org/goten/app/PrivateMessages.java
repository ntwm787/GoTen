package org.goten.app;

import android.util.Base64;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class PrivateMessages {
    static final String PREFIX = "GTENC:";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int FLAGS = Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP;

    static String newKey() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.encodeToString(bytes, FLAGS);
    }

    static boolean validKey(String key) {
        return key.matches("[A-Za-z0-9_-]{43}") && Base64.decode(key, FLAGS).length == 32;
    }

    static java.security.KeyPair makeIdentity() throws GeneralSecurityException {
        java.security.KeyPairGenerator keys = java.security.KeyPairGenerator.getInstance("EC");
        keys.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"), RANDOM);
        return keys.generateKeyPair();
    }

    static String encodeKey(java.security.Key key) {
        return Base64.encodeToString(key.getEncoded(), FLAGS);
    }

    static String agree(String secret, String peer, long localGid, long peerGid) throws GeneralSecurityException {
        java.security.KeyFactory keys = java.security.KeyFactory.getInstance("EC");
        java.security.PrivateKey local = keys.generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(
                Base64.decode(secret, FLAGS)));
        java.security.PublicKey remote = keys.generatePublic(new java.security.spec.X509EncodedKeySpec(
                Base64.decode(peer, FLAGS)));
        javax.crypto.KeyAgreement exchange = javax.crypto.KeyAgreement.getInstance("ECDH");
        exchange.init(local);
        exchange.doPhase(remote, true);
        byte[] context = ByteBuffer.allocate(16).putLong(Math.min(localGid, peerGid))
                .putLong(Math.max(localGid, peerGid)).array();
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(exchange.generateSecret());
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update("GoTen ECDH v1".getBytes(StandardCharsets.US_ASCII));
        mac.update(context);
        return Base64.encodeToString(mac.doFinal(new byte[]{1}), FLAGS);
    }

    static String encrypt(String key, long sender, long receiver, String text) throws GeneralSecurityException {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] cipher = cipher(Cipher.ENCRYPT_MODE, key, sender, receiver, nonce)
                .doFinal(text.getBytes(StandardCharsets.UTF_8));
        return PREFIX + Base64.encodeToString(ByteBuffer.allocate(nonce.length + cipher.length)
                .put(nonce).put(cipher).array(), FLAGS);
    }

    static String decrypt(String key, long sender, long receiver, String text) throws GeneralSecurityException {
        byte[] bytes = Base64.decode(text.substring(PREFIX.length()), FLAGS);
        if (bytes.length < 28) throw new GeneralSecurityException("Incomplete encrypted message");
        byte[] nonce = java.util.Arrays.copyOf(bytes, 12);
        byte[] clear = cipher(Cipher.DECRYPT_MODE, key, sender, receiver, nonce)
                .doFinal(bytes, 12, bytes.length - 12);
        return new String(clear, StandardCharsets.UTF_8);
    }

    private static Cipher cipher(int mode, String key, long sender, long receiver, byte[] nonce)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(Base64.decode(key, FLAGS), "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(ByteBuffer.allocate(16).putLong(sender).putLong(receiver).array());
        return cipher;
    }
}
