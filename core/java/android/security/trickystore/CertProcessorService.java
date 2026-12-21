/*
 * Copyright (C) 2026 crDroid Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.security.trickystore;

import android.os.ServiceManager;
import android.security.postprocessor.CertificateChain;
import android.security.postprocessor.IKeystoreCertificatePostProcessor;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;


/**
 * @hide
 */
public final class CertProcessorService extends IKeystoreCertificatePostProcessor.Stub {
    private static final String TAG = "CertProcessorService";

    static final String SERVICE_NAME = "trickystore_cert_processor.service";

    @Override
    public CertificateChain processKeystoreCertificates(CertificateChain in) {
        if (in == null || in.leafCertificate == null || in.leafCertificate.length == 0) {
            return in;
        }
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            X509Certificate leaf = (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(in.leafCertificate));
            Collection<? extends Certificate> rest = (in.remainingChain == null
                    || in.remainingChain.length == 0)
                    ? Collections.emptyList()
                    : factory.generateCertificates(new ByteArrayInputStream(in.remainingChain));

            List<Certificate> chain = new ArrayList<>(rest.size() + 1);
            chain.add(leaf);
            chain.addAll(rest);
            Certificate[] original = chain.toArray(new Certificate[0]);

            Certificate[] hacked = CertificateHacker.hackCertificateChain(original, null);
            if (hacked == null || hacked == original || hacked.length == 0) {
                return in;
            }

            CertificateChain out = new CertificateChain();
            out.leafCertificate = hacked[0].getEncoded();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            for (int i = 1; i < hacked.length; i++) {
                baos.write(hacked[i].getEncoded());
            }
            out.remainingChain = baos.toByteArray();
            Log.i(TAG, "Re-signed attestation leaf with keybox (" + hacked.length
                    + " certificates)");
            return out;
        } catch (CertificateException | IOException e) {
            Log.w(TAG, "Failed to post-process certificate chain: " + e);
            return in;
        }
    }


    public static void register() {
        try {
            ServiceManager.addService(SERVICE_NAME, new CertProcessorService());
            Log.i(TAG, "Registered " + SERVICE_NAME);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to register " + SERVICE_NAME, t);
        }
    }
}
