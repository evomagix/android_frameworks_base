/*
 * SPDX-FileCopyrightText: CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.util.custom;

import android.app.ActivityThread;
import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;

import com.android.internal.org.bouncycastle.asn1.ASN1Boolean;
import com.android.internal.org.bouncycastle.asn1.ASN1Encodable;
import com.android.internal.org.bouncycastle.asn1.ASN1EncodableVector;
import com.android.internal.org.bouncycastle.asn1.ASN1Enumerated;
import com.android.internal.org.bouncycastle.asn1.ASN1InputStream;
import com.android.internal.org.bouncycastle.asn1.ASN1Integer;
import com.android.internal.org.bouncycastle.asn1.ASN1ObjectIdentifier;
import com.android.internal.org.bouncycastle.asn1.ASN1OctetString;
import com.android.internal.org.bouncycastle.asn1.ASN1Primitive;
import com.android.internal.org.bouncycastle.asn1.ASN1Sequence;
import com.android.internal.org.bouncycastle.asn1.ASN1TaggedObject;
import com.android.internal.org.bouncycastle.asn1.DERBitString;
import com.android.internal.org.bouncycastle.asn1.DERNull;
import com.android.internal.org.bouncycastle.asn1.DEROctetString;
import com.android.internal.org.bouncycastle.asn1.DERSequence;
import com.android.internal.org.bouncycastle.asn1.DERTaggedObject;
import com.android.internal.org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import com.android.internal.org.bouncycastle.asn1.x509.CertificateList;
import com.android.internal.org.bouncycastle.asn1.x509.Extension;
import com.android.internal.org.bouncycastle.asn1.x509.Extensions;
import com.android.internal.org.bouncycastle.asn1.x509.ExtensionsGenerator;
import com.android.internal.org.bouncycastle.asn1.x509.TBSCertificate;
import com.android.internal.org.bouncycastle.asn1.x509.V3TBSCertificateGenerator;
import com.android.internal.org.bouncycastle.asn1.x500.X500Name;
import com.android.internal.org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import com.android.internal.org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import javax.xml.parsers.DocumentBuilderFactory;

public final class KeyboxImitationHooks {

    private static final String TAG = "KeyboxImitationHooks";
    private static final String KEYBOX_FILE = "/data/system/keybox.xml";
    private static final String ATTESTATION_OID = "1.3.6.1.4.1.11129.2.1.17";

    private static String sCachedXml;
    private static KeyboxData sCachedKeybox;

    private static final class KeyboxData {
        final PrivateKey ecKey;
        final List<X509Certificate> ecChain;
        final PrivateKey rsaKey;
        final List<X509Certificate> rsaChain;

        KeyboxData(PrivateKey ecKey, List<X509Certificate> ecChain,
                   PrivateKey rsaKey, List<X509Certificate> rsaChain) {
            this.ecKey = ecKey;
            this.ecChain = ecChain;
            this.rsaKey = rsaKey;
            this.rsaChain = rsaChain;
        }

        boolean isValid() {
            return (ecKey != null && !ecChain.isEmpty()) || (rsaKey != null && !rsaChain.isEmpty());
        }
    }

    private KeyboxImitationHooks() {}

    public static boolean hasKeybox() {
        KeyboxData data = getKeyboxData();
        return data != null && data.isValid();
    }

    public static Certificate[] onEngineGetCertificateChain(Certificate[] chain) {
        if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate)) {
            return chain;
        }

        String proc = Application.getProcessName();
        if (!"com.google.android.gms.unstable".equals(proc)
                && !"com.android.vending".equals(proc)) {
            return chain;
        }

        KeyboxData kb = getKeyboxData();
        if (kb == null || !kb.isValid()) {
            return chain;
        }

        try {
            X509Certificate leaf = (X509Certificate) chain[0];
            if (leaf.getExtensionValue(ATTESTATION_OID) == null) {
                return chain;
            }

            boolean isEc = "EC".equalsIgnoreCase(leaf.getPublicKey().getAlgorithm());
            PrivateKey signKey = isEc ? kb.ecKey : kb.rsaKey;
            List<X509Certificate> issuerChain = isEc ? kb.ecChain : kb.rsaChain;
            if (signKey == null || issuerChain.isEmpty()) {
                return chain;
            }

            X509Certificate forgedLeaf = forgeLeafCertificate(leaf, signKey, issuerChain.get(0), isEc);
            Certificate[] out = new Certificate[issuerChain.size() + 1];
            out[0] = forgedLeaf;
            for (int i = 0; i < issuerChain.size(); i++) {
                out[i + 1] = issuerChain.get(i);
            }
            Log.i(TAG, "Injected spoofed attestation chain for " + proc);
            return out;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to spoof attestation chain", t);
            return chain;
        }
    }

    private static X509Certificate forgeLeafCertificate(
            X509Certificate origLeaf, PrivateKey signKey, X509Certificate issuerCert, boolean isEc)
            throws Exception {
        com.android.internal.org.bouncycastle.asn1.x509.Certificate origBcCert =
                com.android.internal.org.bouncycastle.asn1.x509.Certificate.getInstance(
                        origLeaf.getEncoded());
        TBSCertificate origTbs = origBcCert.getTBSCertificate();

        AlgorithmIdentifier sigAlgId = isEc
                ? new AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
                : new AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE);

        V3TBSCertificateGenerator builder = new V3TBSCertificateGenerator();
        builder.setSerialNumber(origTbs.getSerialNumber());
        builder.setSignature(sigAlgId);
        builder.setIssuer(X500Name.getInstance(issuerCert.getSubjectX500Principal().getEncoded()));
        builder.setStartDate(origTbs.getStartDate());
        builder.setEndDate(origTbs.getEndDate());
        builder.setSubject(origTbs.getSubject());
        builder.setSubjectPublicKeyInfo(origTbs.getSubjectPublicKeyInfo());

        Extensions origExts = origTbs.getExtensions();
        ExtensionsGenerator extGen = new ExtensionsGenerator();
        for (ASN1ObjectIdentifier oid : origExts.getExtensionOIDs()) {
            Extension ext = origExts.getExtension(oid);
            if (ATTESTATION_OID.equals(oid.getId())) {
                byte[] patched = patchAttestationExtension(ext.getExtnValue().getOctets());
                extGen.addExtension(oid, ext.isCritical(), patched);
            } else {
                extGen.addExtension(ext);
            }
        }
        builder.setExtensions(extGen.generate());

        TBSCertificate newTbs = builder.generateTBSCertificate();
        byte[] tbsBytes = newTbs.getEncoded();

        Signature signer = Signature.getInstance(isEc ? "SHA256withECDSA" : "SHA256withRSA");
        signer.initSign(signKey);
        signer.update(tbsBytes);
        byte[] sigBytes = signer.sign();

        ASN1EncodableVector v = new ASN1EncodableVector();
        v.add(newTbs);
        v.add(sigAlgId);
        v.add(new DERBitString(sigBytes));

        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(new DERSequence(v).getEncoded()));
    }

    private static byte[] patchAttestationExtension(byte[] extBytes) throws Exception {
        ASN1Sequence keyDesc;
        try (ASN1InputStream in = new ASN1InputStream(extBytes)) {
            keyDesc = (ASN1Sequence) in.readObject();
        }

        // KeyDescription ::= SEQUENCE { attestationVersion, attestationSecurityLevel,
        //   keymasterVersion, keymasterSecurityLevel, attestationChallenge, uniqueId,
        //   softwareEnforced, teeEnforced }
        ASN1Encodable[] items = keyDesc.toArray();
        ASN1Sequence teeEnforced = (ASN1Sequence) items[7];

        ASN1EncodableVector newTee = new ASN1EncodableVector();
        boolean rootOfTrustPatched = false;

        for (ASN1Encodable enc : teeEnforced) {
            ASN1TaggedObject tagged = (ASN1TaggedObject) enc;
            if (tagged.getTagNo() == 704) { // RootOfTrust
                ASN1Sequence oldRot = (ASN1Sequence) tagged.getBaseObject();
                ASN1Encodable[] rotItems = oldRot.toArray();

                byte[] bootKey = (rotItems.length > 0 && rotItems[0] instanceof ASN1OctetString)
                        ? ((ASN1OctetString) rotItems[0]).getOctets()
                        : randomBytes(32);
                byte[] bootHash = (rotItems.length > 3 && rotItems[3] instanceof ASN1OctetString)
                        ? ((ASN1OctetString) rotItems[3]).getOctets()
                        : randomBytes(32);

                ASN1EncodableVector rotVec = new ASN1EncodableVector();
                rotVec.add(new DEROctetString(bootKey));
                rotVec.add(ASN1Boolean.TRUE);        // deviceLocked = true
                rotVec.add(new ASN1Enumerated(0));   // verifiedBootState = VERIFIED (0)
                rotVec.add(new DEROctetString(bootHash));

                newTee.add(new DERTaggedObject(true, 704, new DERSequence(rotVec)));
                rootOfTrustPatched = true;
            } else {
                newTee.add(tagged);
            }
        }

        if (!rootOfTrustPatched) {
            ASN1EncodableVector rotVec = new ASN1EncodableVector();
            rotVec.add(new DEROctetString(randomBytes(32)));
            rotVec.add(ASN1Boolean.TRUE);
            rotVec.add(new ASN1Enumerated(0));
            rotVec.add(new DEROctetString(randomBytes(32)));
            newTee.add(new DERTaggedObject(true, 704, new DERSequence(rotVec)));
        }

        items[7] = new DERSequence(newTee);
        return new DERSequence(items).getEncoded();
    }

    private static byte[] randomBytes(int len) {
        byte[] b = new byte[len];
        ThreadLocalRandom.current().nextBytes(b);
        return b;
    }

    private static synchronized KeyboxData getKeyboxData() {
        String xml = readKeyboxXml();
        if (TextUtils.isEmpty(xml)) {
            sCachedXml = null;
            sCachedKeybox = null;
            return null;
        }
        if (xml.equals(sCachedXml) && sCachedKeybox != null) {
            return sCachedKeybox;
        }
        sCachedXml = xml;
        sCachedKeybox = parseKeyboxXml(xml);
        return sCachedKeybox;
    }

    private static String readKeyboxXml() {
        try {
            Context ctx = ActivityThread.currentApplication();
            if (ctx != null) {
                ContentResolver cr = ctx.getContentResolver();
                if (cr != null) {
                    String val = Settings.Secure.getString(cr, "custom_keybox_xml");
                    if (!TextUtils.isEmpty(val)) {
                        return val;
                    }
                }
            }
        } catch (Throwable ignored) { }

        try {
            File f = new File(KEYBOX_FILE);
            if (f.exists() && f.canRead()) {
                return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) { }

        return null;
    }

    private static KeyboxData parseKeyboxXml(String xml) {
        try {
            Document doc = DocumentBuilderFactory.newInstance()
                    .newDocumentBuilder()
                    .parse(new InputSource(new StringReader(xml)));

            PrivateKey ecKey = null;
            List<X509Certificate> ecChain = new ArrayList<>();
            PrivateKey rsaKey = null;
            List<X509Certificate> rsaChain = new ArrayList<>();

            NodeList keys = doc.getElementsByTagName("Key");
            for (int i = 0; i < keys.getLength(); i++) {
                Element keyEl = (Element) keys.item(i);
                String alg = keyEl.getAttribute("algorithm");

                NodeList privNodes = keyEl.getElementsByTagName("PrivateKey");
                if (privNodes.getLength() == 0) continue;
                String privPem = privNodes.item(0).getTextContent().trim();

                NodeList certNodes = keyEl.getElementsByTagName("Certificate");
                List<X509Certificate> certs = new ArrayList<>();
                for (int j = 0; j < certNodes.getLength(); j++) {
                    String certPem = certNodes.item(j).getTextContent().trim();
                    certs.add(parseCert(certPem));
                }

                if ("ecdsa".equalsIgnoreCase(alg) || "ec".equalsIgnoreCase(alg)) {
                    ecKey = parsePrivateKey(privPem, "EC");
                    ecChain = certs;
                } else if ("rsa".equalsIgnoreCase(alg)) {
                    rsaKey = parsePrivateKey(privPem, "RSA");
                    rsaChain = certs;
                }
            }

            KeyboxData data = new KeyboxData(ecKey, ecChain, rsaKey, rsaChain);
            return data.isValid() ? data : null;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to parse keybox XML", t);
            return null;
        }
    }

    private static PrivateKey parsePrivateKey(String pem, String alg) throws Exception {
        String clean = pem.replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s+", "");
        byte[] der = Base64.decode(clean, Base64.DEFAULT);
        return KeyFactory.getInstance(alg).generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static X509Certificate parseCert(String pem) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8)));
    }
}
