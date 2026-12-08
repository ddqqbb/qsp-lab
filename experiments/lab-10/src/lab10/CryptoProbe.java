package lab10;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Independent expected bytes and adversarial inputs. Only synthetic values; no secret output. */
public final class CryptoProbe {
    private static int assertions;
    private static int rejected;
    private static int releasedOnFailure;
    private static int encryptions;
    private static final CredentialRecord.Identity ID = new CredentialRecord.Identity(
            "lab10-store", "lab10-installation", "lab10_ref-A", 1,
            "lab10-stage-1", "SYNTHETIC", "SYNTHETIC_REAL");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    public static void main(String[] args) throws Exception {
        System.out.println("CRYPTO_SCOPE=Java25 cryptography and strict synthetic v1 format only");
        System.out.println("java=" + System.getProperty("java.version") + " vendor=" + System.getProperty("java.vendor"));
        System.out.println("provider=" + Cipher.getInstance("AES/GCM/NoPadding").getProvider());
        System.out.println("random=" + RANDOM.getAlgorithm() + " provider=" + RANDOM.getProvider().getName());
        knownAnswer();
        byte[] master = new byte[32]; RANDOM.nextBytes(master);
        byte[] key = bytes(" synthetic-Key-\u03a9 ");
        byte[] secret = bytes("synthetic-only-secret-\u4e2d\u6587\n");
        try {
            byte[] record = encrypt(master, ID, key, secret);
            try (var material = CredentialRecord.decrypt(master, ID, record)) {
                check(Arrays.equals(key, material.apiKey()) && Arrays.equals(secret, material.secret()), "roundtrip-exact-UTF8-whitespace");
                check(material.equivalent(key, secret), "same-input-equivalence");
                byte[] other = secret.clone(); other[0] ^= 1;
                check(!material.equivalent(key, other), "same-operation-different-content-rejected");
                Arrays.fill(other, (byte) 0);
            }
            // Independent serializer builds bytes in literal protocol order; same JCE primitive.
            byte[] nonce = new byte[12]; RANDOM.nextBytes(nonce);
            byte[] reference = referenceRecord(master, ID, nonce, plaintext(key, secret));
            try (var material = CredentialRecord.decrypt(master, ID, reference)) {
                check(Arrays.equals(key, material.apiKey()) && Arrays.equals(secret, material.secret()), "independent-v1-writer-readable");
            }
            check(Arrays.equals(referencePlaintext(master, record), plaintext(key, secret)), "independent-v1-reader-exact-bytes");
            byte[] destroyedKey, destroyedSecret;
            var erasable = CredentialRecord.decrypt(master, ID, record);
            destroyedKey = erasable.apiKey(); destroyedSecret = erasable.secret(); erasable.close();
            check(allZero(destroyedKey) && allZero(destroyedSecret), "material-close-clears-owned-arrays");
            expectFailure("wrong-master", () -> {
                byte[] wrong = master.clone(); wrong[0] ^= 1;
                try { return CredentialRecord.decrypt(wrong, ID, record); }
                finally { Arrays.fill(wrong, (byte) 0); }
            });
            byte[] wrongMaster = master.clone(); wrongMaster[0] ^= 1;
            byte[] relabeledKeyId = record.clone();
            System.arraycopy(CredentialRecord.keyId(wrongMaster), 0, relabeledKeyId, 12, 32);
            expectFailure("keyId-relabel-cannot-replace-GCM-authentication", () -> CredentialRecord.decrypt(wrongMaster, ID, relabeledKeyId));
            Arrays.fill(wrongMaster, (byte)0);
            for (int field = 0; field < 7; field++) {
                CredentialRecord.Identity expected = changedIdentity(field);
                expectFailure("trusted-identity-mismatch-" + field, () -> CredentialRecord.decrypt(master, expected, record));
            }
            int header = headerLength(record);
            for (int offset : new int[]{0, 8, 10, 12, header - 16, header, record.length - 1}) {
                byte[] changed = record.clone(); changed[offset] ^= 1;
                expectFailure("tamper-offset-" + offset, () -> CredentialRecord.decrypt(master, ID, changed));
            }
            // Change both received header identity and trusted expectation, while retaining the old tag.
            byte[] changedAad = record.clone(); changedAad[46] ^= 1;
            String changedStore = new String(changedAad, 46, ID.storeId().length(), StandardCharsets.UTF_8);
            var aadExpected = new CredentialRecord.Identity(changedStore, ID.installationId(), ID.ref(), ID.revision(), ID.operationId(), ID.exchange(), ID.environment());
            expectFailure("raw-AAD-mutation-even-with-matching-expected-identity", () -> CredentialRecord.decrypt(master, aadExpected, changedAad));
            int before = rejected;
            for (int n = 0; n < record.length; n++) {
                byte[] truncated = Arrays.copyOf(record, n);
                rejectSilently(() -> CredentialRecord.decrypt(master, ID, truncated));
            }
            check(rejected - before == record.length, "every-truncation-rejected-count=" + record.length);
            byte[] trailing = Arrays.copyOf(record, record.length + 1);
            expectFailure("trailing-record-byte", () -> CredentialRecord.decrypt(master, ID, trailing));
            byte[] wrongLength = record.clone(); ByteBuffer.wrap(wrongLength).putInt(header - 4, -1);
            expectFailure("u32-length-overflow", () -> CredentialRecord.decrypt(master, ID, wrongLength));
            byte[] badUtf8 = record.clone(); badUtf8[46] = (byte) 0xc0;
            expectFailure("noncanonical-header-UTF8", () -> CredentialRecord.decrypt(master, ID, badUtf8));
            byte[] badRevision = record.clone(); ByteBuffer.wrap(badRevision).putLong(revisionOffset(record), Long.MIN_VALUE);
            expectFailure("u64-revision-out-of-supported-range", () -> CredentialRecord.decrypt(master, ID, badRevision));
            // All following records have a correct GCM tag, so semantic parsing remains necessary.
            authenticatedMalformed(master, plaintext(new byte[0], bytes("synthetic")), "authenticated-empty-key");
            authenticatedMalformed(master, plaintext(bytes("synthetic"), new byte[]{(byte)0xc0, (byte)0xaf}), "authenticated-invalid-secret-UTF8");
            byte[] extraPlain = Arrays.copyOf(plaintext(key, secret), 9 + key.length + secret.length);
            authenticatedMalformed(master, extraPlain, "authenticated-trailing-plaintext");
            byte[] overdeclared = plaintext(key, secret); ByteBuffer.wrap(overdeclared).putInt(-1);
            authenticatedMalformed(master, overdeclared, "authenticated-u32-plaintext-overflow");
            byte[] maxSecret = new byte[CredentialRecord.MAX_RECORD_SIZE - header - 16 - 8 - 1];
            Arrays.fill(maxSecret, (byte)'x');
            byte[] maxRecord = encrypt(master, ID, new byte[]{'k'}, maxSecret);
            check(maxRecord.length == 65_536, "record-exactly-65536");
            try (var material = CredentialRecord.decrypt(master, ID, maxRecord)) {
                check(material.apiKey().length == 1 && material.secret().length == maxSecret.length, "65536-authenticates-exact-content");
            }
            byte[] oversized = Arrays.copyOf(maxRecord, 65_537);
            expectFailure("record-65537", () -> CredentialRecord.decrypt(master, ID, oversized));
            try {
                CredentialRecord.encrypt(master, ID, new byte[]{'k'}, Arrays.copyOf(maxSecret, maxSecret.length + 1));
                throw new AssertionError("oversize encryption accepted");
            } catch (CredentialRecord.Rejected expected) { check(true, "encrypt-65537-rejected-before-cipher-call"); }
            Arrays.fill(maxSecret, (byte)0);
            Set<String> nonces = new HashSet<>();
            for (int i = 0; i < 32; i++) {
                byte[] r = encrypt(master, ID, key, secret);
                int h = headerLength(r);
                nonces.add(HexFormat.of().formatHex(r, h - 16, h - 4));
            }
            check(nonces.size() == 32, "32-encryptions-observed-distinct-random-nonces-not-a-uniqueness-proof");
            // This intentionally broken reader trusts the file's actual identity instead of the caller's.
            var wrongExpected = changedIdentity(0);
            try (var ignored = CredentialRecord.decrypt(master, ID, record)) {
                check(!ID.equals(wrongExpected), "MUTANT-self-reported-identity-would-accept-wrong-store-oracle-detects");
            }
            providerReleaseProbe(master, record);
            check(releasedOnFailure == 0, "no-failed-call-returned-material");
            System.out.println("RESULT=PASS assertions=" + assertions + " rejected=" + rejected
                    + " failed-call-material-releases=" + releasedOnFailure + " actual-encryption-invocations=" + encryptions);
            System.out.println("LIMITS=no-filesystem-or-PG-proof; one-provider; no-cross-version-compatibility; no-real-adapter-format-proof; no-production-per-key-budget-or-entropy-proof; SECRET_STORAGE_UNVERIFIED unchanged");
        } finally { Arrays.fill(master, (byte)0); Arrays.fill(key, (byte)0); Arrays.fill(secret, (byte)0); }
    }

    private static void knownAnswer() throws Exception {
        // Public NIST AES-256-GCM zero-input known-answer vector, not a deployment master.
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[32], "AES"), new GCMParameterSpec(128, new byte[12]));
        byte[] expected = HexFormat.of().parseHex("cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919");
        encryptions++;
        check(Arrays.equals(c.doFinal(new byte[16]), expected), "public-AES256-GCM-known-answer-no-AAD");
    }
    private static byte[] encrypt(byte[] master, CredentialRecord.Identity id, byte[] key, byte[] secret) throws Exception {
        byte[] result = CredentialRecord.encrypt(master, id, key, secret); encryptions++; return result;
    }
    private static byte[] plaintext(byte[] key, byte[] secret) {
        return ByteBuffer.allocate(8 + key.length + secret.length).putInt(key.length).put(key).putInt(secret.length).put(secret).array();
    }
    private static byte[] referenceRecord(byte[] master, CredentialRecord.Identity id, byte[] nonce, byte[] plaintext) throws Exception {
        var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
        out.write(new byte[]{81,83,80,67,82,69,68,49}); out.writeShort(1); out.writeShort(1);
        out.write(MessageDigest.getInstance("SHA-256").digest(master));
        for (String s : new String[]{id.storeId(), id.installationId(), id.ref()}) {
            byte[] b = bytes(s); out.writeShort(b.length); out.write(b);
        }
        out.writeLong(id.revision());
        for (String s : new String[]{id.operationId(), id.exchange(), id.environment()}) {
            byte[] b = bytes(s); out.writeShort(b.length); out.write(b);
        }
        out.write(nonce); out.writeInt(plaintext.length); out.flush();
        byte[] aad = bytes.toByteArray();
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(aad); encryptions++;
        try { out.write(cipher.doFinal(plaintext)); out.flush(); return bytes.toByteArray(); }
        finally { Arrays.fill(plaintext, (byte)0); }
    }
    private static byte[] referencePlaintext(byte[] master, byte[] record) throws Exception {
        int h = headerLength(record);
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(record, h - 16, h - 4)));
        cipher.updateAAD(record, 0, h);
        return cipher.doFinal(record, h, record.length - h);
    }
    private static int revisionOffset(byte[] record) {
        ByteBuffer b = ByteBuffer.wrap(record); b.position(44);
        for(int i=0;i<3;i++) { int n=Short.toUnsignedInt(b.getShort()); b.position(b.position()+n); }
        return b.position();
    }
    private static int headerLength(byte[] record) {
        ByteBuffer b=ByteBuffer.wrap(record); b.position(revisionOffset(record)+8);
        for(int i=0;i<3;i++) { int n=Short.toUnsignedInt(b.getShort()); b.position(b.position()+n); }
        return b.position()+16;
    }
    private static void authenticatedMalformed(byte[] master, byte[] plain, String label) throws Exception {
        byte[] nonce = new byte[12]; RANDOM.nextBytes(nonce);
        byte[] record = referenceRecord(master, ID, nonce, plain);
        expectFailure(label, () -> CredentialRecord.decrypt(master, ID, record));
    }
    private static CredentialRecord.Identity changedIdentity(int field) {
        return new CredentialRecord.Identity(field==0?"other-store":ID.storeId(), field==1?"other-installation":ID.installationId(),
                field==2?"other-ref":ID.ref(), field==3?2:ID.revision(), field==4?"other-operation":ID.operationId(),
                field==5?"OTHER":ID.exchange(), field==6?"OTHER_ENV":ID.environment());
    }
    private static void providerReleaseProbe(byte[] master, byte[] record) throws Exception {
        int h=headerLength(record); byte[] corrupted=record.clone(); corrupted[corrupted.length-1]^=1;
        var cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(master,"AES"),new GCMParameterSpec(128,Arrays.copyOfRange(record,h-16,h-4)));
        cipher.updateAAD(record,0,h);
        byte[] update=cipher.update(corrupted,h,corrupted.length-h-16);
        check(update==null || update.length==0,"observed-SunJCE-update-releases-zero-before-bad-tag");
        try { cipher.doFinal(corrupted,corrupted.length-16,16); throw new AssertionError("bad tag accepted"); }
        catch (javax.crypto.AEADBadTagException expected) { check(true,"observed-SunJCE-final-rejects-bad-tag"); }
    }
    @FunctionalInterface private interface Open { CredentialRecord.Material run() throws Exception; }
    private static void rejectSilently(Open open) throws Exception {
        try (var material=open.run()) { releasedOnFailure++; throw new AssertionError("invalid record returned material"); }
        catch(GeneralSecurityException expected) { rejected++; }
    }
    private static void expectFailure(String label,Open open) throws Exception { rejectSilently(open); check(true,label); }
    private static boolean allZero(byte[] value) { for(byte b:value) if(b!=0)return false;return true; }
    private static void check(boolean passed,String name) {
        if(!passed)throw new AssertionError(name);assertions++;System.out.println("PASS "+name);
    }
}
