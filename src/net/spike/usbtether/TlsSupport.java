package net.spike.usbtether;

import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class TlsSupport {
    private TlsSupport() { }

    static SSLSocket createSocket(MuxSocket muxSocket) throws Exception {
        CertificateFactory certificates = CertificateFactory.getInstance("X.509");
        Certificate host = certificates.generateCertificate(new ByteArrayInputStream(pem(ApplePairRecord.HOST_CERTIFICATE)));
        Certificate root = certificates.generateCertificate(new ByteArrayInputStream(pem(ApplePairRecord.ROOT_CERTIFICATE)));
        X509Certificate device = (X509Certificate) certificates.generateCertificate(
                new ByteArrayInputStream(pem(ApplePairRecord.DEVICE_CERTIFICATE)));
        PrivateKey key = readPrivateKey();

        KeyStore keys = KeyStore.getInstance("PKCS12");
        keys.load(null, null);
        keys.setKeyEntry("host", key, new char[0], new Certificate[]{host, root});
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, new char[0]);

        TrustManager[] pinningTrust = new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) { }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain.length == 0 || !Arrays.equals(chain[0].getEncoded(), device.getEncoded())) {
                    throw new CertificateException("device certificate does not match pairing record");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};

        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), pinningTrust, null);
        SSLSocketFactory factory = context.getSocketFactory();
        SSLSocket socket = (SSLSocket) factory.createSocket(muxSocket, "iPhone", 62078, false);
        socket.setUseClientMode(true);
        socket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
        return socket;
    }

    private static PrivateKey readPrivateKey() throws Exception {
        String pem = new String(pem(ApplePairRecord.HOST_PRIVATE_KEY), StandardCharsets.US_ASCII);
        String encoded = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        byte[] der = Base64.decode(encoded, Base64.DEFAULT);
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static byte[] pem(String value) {
        return Base64.decode(value, Base64.DEFAULT);
    }
}
