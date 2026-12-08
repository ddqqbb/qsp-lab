package lab10;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Minimal AC-08 v1 codec. Authentication is technical evidence, never business permission.
 * File access, lifecycle admission and the deployment's per-key 2^32 encryption bound
 * belong to the caller; this experiment does not claim a persistent invocation counter.
 */
public final class CredentialRecord {
    public static final int MAX_RECORD_SIZE = 65_536;
    private static final byte[] MAGIC = "QSPCRED1".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();
    private CredentialRecord() {}

    public record Identity(String storeId, String installationId, String ref, long revision,
                           String operationId, String exchange, String environment) {}

    /** Caller owns these short-lived arrays. close() wipes them; no Strings hold secrets here. */
    public static final class Material implements AutoCloseable {
        private final byte[] apiKey;
        private final byte[] secret;
        private boolean closed;
        private Material(byte[] apiKey, byte[] secret) { this.apiKey = apiKey; this.secret = secret; }
        public byte[] apiKey() { requireOpen(); return apiKey; }
        public byte[] secret() { requireOpen(); return secret; }
        public boolean equivalent(byte[] candidateKey, byte[] candidateSecret) {
            requireOpen();
            // Evaluate both comparisons. Neither digest nor candidate is persisted.
            boolean a = MessageDigest.isEqual(apiKey, candidateKey);
            boolean b = MessageDigest.isEqual(secret, candidateSecret);
            return a & b;
        }
        private void requireOpen() { if (closed) throw new IllegalStateException("material closed"); }
        @Override public void close() {
            Arrays.fill(apiKey, (byte) 0); Arrays.fill(secret, (byte) 0); closed = true;
        }
    }

    public static final class Rejected extends GeneralSecurityException {
        private Rejected() { super("credential record rejected"); }
    }

    public static byte[] keyId(byte[] master) throws GeneralSecurityException {
        require(master != null && master.length == 32);
        return MessageDigest.getInstance("SHA-256").digest(master);
    }

    public static byte[] encrypt(byte[] master, Identity identity, byte[] apiKey, byte[] secret)
            throws GeneralSecurityException {
        validateIdentity(identity);
        require(master != null && master.length == 32);
        require(apiKey != null && secret != null && apiKey.length > 0 && secret.length > 0);
        long plainLength = 8L + apiKey.length + secret.length;
        require(plainLength <= MAX_RECORD_SIZE);
        validUtf8(apiKey); validUtf8(secret);
        byte[] nonce = new byte[12]; RANDOM.nextBytes(nonce);
        byte[] header = header(master, identity, nonce, (int) plainLength);
        require((long) header.length + plainLength + 16 <= MAX_RECORD_SIZE);
        byte[] plaintext = ByteBuffer.allocate((int) plainLength).putInt(apiKey.length)
                .put(apiKey).putInt(secret.length).put(secret).array();
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(header);
            byte[] encrypted = cipher.doFinal(plaintext);
            return ByteBuffer.allocate(header.length + encrypted.length).put(header).put(encrypted).array();
        } finally { Arrays.fill(plaintext, (byte) 0); }
    }

    /** Input must already be read with an external 65537-byte cap from a proven safe object.
     * All authentication and syntax checks finish before Material is constructed/returned.
     */
    public static Material decrypt(byte[] master, Identity expected, byte[] record)
            throws GeneralSecurityException {
        validateIdentity(expected);
        require(master != null && master.length == 32);
        require(record != null && record.length <= MAX_RECORD_SIZE && record.length >= 44);
        ByteBuffer input = ByteBuffer.wrap(record);
        try {
            require(Arrays.equals(read(input, 8), MAGIC));
            require(Short.toUnsignedInt(input.getShort()) == 1);
            require(Short.toUnsignedInt(input.getShort()) == 1);
            require(MessageDigest.isEqual(read(input, 32), keyId(master)));
            String store = readText(input), installation = readText(input), ref = readText(input);
            long revision = input.getLong();
            String operation = readText(input), exchange = readText(input), environment = readText(input);
            Identity actual = new Identity(store, installation, ref, revision, operation, exchange, environment);
            validateIdentity(actual);
            require(actual.equals(expected));
            byte[] nonce = read(input, 12);
            long length = Integer.toUnsignedLong(input.getInt());
            int headerLength = input.position();
            require(length >= 10 && length <= MAX_RECORD_SIZE);
            require((long) headerLength + length + 16 == record.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, nonce));
            // Authenticate the original bytes, not reserialized normalized fields.
            cipher.updateAAD(record, 0, headerLength);
            byte[] plaintext = cipher.doFinal(record, headerLength, record.length - headerLength);
            try { return parsePlaintext(plaintext); }
            finally { Arrays.fill(plaintext, (byte) 0); }
        } catch (java.nio.BufferUnderflowException | IndexOutOfBoundsException ex) {
            throw new Rejected();
        } catch (javax.crypto.AEADBadTagException ex) {
            throw new Rejected();
        }
    }

    private static Material parsePlaintext(byte[] plaintext) throws GeneralSecurityException {
        ByteBuffer input = ByteBuffer.wrap(plaintext);
        byte[] apiKey = null, secret = null;
        boolean returned = false;
        try {
            apiKey = readSecret(input); secret = readSecret(input);
            require(!input.hasRemaining());
            Material material = new Material(apiKey, secret);
            returned = true;
            return material;
        } finally {
            if (!returned) {
                if (apiKey != null) Arrays.fill(apiKey, (byte) 0);
                if (secret != null) Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private static byte[] readSecret(ByteBuffer input) throws GeneralSecurityException {
        require(input.remaining() >= 4);
        long length = Integer.toUnsignedLong(input.getInt());
        require(length > 0 && length <= input.remaining());
        byte[] value = read(input, (int) length);
        try { validUtf8(value); return value; }
        catch (GeneralSecurityException ex) { Arrays.fill(value, (byte) 0); throw ex; }
    }

    private static byte[] header(byte[] master, Identity id, byte[] nonce, int length)
            throws GeneralSecurityException {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            output.write(MAGIC); output.writeShort(1); output.writeShort(1); output.write(keyId(master));
            writeText(output, id.storeId()); writeText(output, id.installationId()); writeText(output, id.ref());
            output.writeLong(id.revision()); writeText(output, id.operationId());
            writeText(output, id.exchange()); writeText(output, id.environment());
            output.write(nonce); output.writeInt(length); output.flush();
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new AssertionError(impossible); }
    }

    private static void validateIdentity(Identity id) throws GeneralSecurityException {
        require(id != null && id.revision() > 0 && id.ref() != null && id.ref().matches("[A-Za-z0-9_-]+"));
        for (String field : new String[]{id.storeId(), id.installationId(), id.ref(),
                id.operationId(), id.exchange(), id.environment()}) {
            require(field != null && !field.isEmpty());
            require(strictEncode(field).length <= 65_535);
        }
    }

    private static void writeText(DataOutputStream output, String field)
            throws IOException, GeneralSecurityException {
        byte[] bytes = strictEncode(field);
        require(bytes.length > 0 && bytes.length <= 65_535);
        output.writeShort(bytes.length); output.write(bytes);
    }

    private static String readText(ByteBuffer input) throws GeneralSecurityException {
        int length = Short.toUnsignedInt(input.getShort());
        require(length > 0 && length <= input.remaining());
        byte[] bytes = read(input, length);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) { throw new Rejected(); }
    }

    private static byte[] strictEncode(String value) throws GeneralSecurityException {
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value));
            byte[] result = new byte[bytes.remaining()]; bytes.get(result); return result;
        } catch (CharacterCodingException ex) { throw new Rejected(); }
    }

    private static void validUtf8(byte[] bytes) throws GeneralSecurityException {
        // Explicit erasable char buffer; do not manufacture a secret String for validation.
        char[] characters = new char[bytes.length];
        try {
            var decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            var result = decoder.decode(ByteBuffer.wrap(bytes), CharBuffer.wrap(characters), true);
            if (result.isError()) result.throwException();
            require(!result.isOverflow());
        } catch (CharacterCodingException ex) { throw new Rejected(); }
        finally { Arrays.fill(characters, '\0'); }
    }

    private static byte[] read(ByteBuffer input, int length) throws GeneralSecurityException {
        require(length >= 0 && length <= input.remaining());
        byte[] bytes = new byte[length]; input.get(bytes); return bytes;
    }
    private static void require(boolean accepted) throws Rejected { if (!accepted) throw new Rejected(); }
}
