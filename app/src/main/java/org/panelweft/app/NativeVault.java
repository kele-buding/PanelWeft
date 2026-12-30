package org.panelweft.app;

import com.sun.jna.*;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

/** OS adapters use only app-specific generic-password entries. No process arguments or fallback files. */
final class NativeVault {
    private NativeVault() {}

    static NativeCredentialStore.Vault load() {
        if (Platform.isMac()) return new Keychain();
        if (Platform.isWindows()) return new CredentialManager();
        return null;
    }

    private static void check(boolean success) {
        if (!success) throw new IllegalStateException("System credential operation failed");
    }

    // Generic secret blobs are deliberately opaque to the OS. No immutable Java String carries a key.
    private static Memory encode(char[] secret) {
        var bytes = new Memory(secret.length * 2L);
        for (int i = 0; i < secret.length; i++) bytes.setShort(i * 2L, (short) secret[i]);
        return bytes;
    }

    private static char[] decode(Pointer bytes, long count) {
        check(bytes != null && count > 0 && count <= 2560 && count % 2 == 0);
        char[] result = new char[(int) count / 2];
        for (int i = 0; i < result.length; i++) result[i] = (char) bytes.getShort(i * 2L);
        return result;
    }

    interface Windows extends StdCallLibrary {
        boolean CredWriteW(Credential credential, int flags);
        boolean CredReadW(WString target, int type, int flags, PointerByReference out);
        boolean CredDeleteW(WString target, int type, int flags);
        void CredFree(Pointer allocation);
    }

    @Structure.FieldOrder({"flags", "type", "target", "comment", "timestamp", "size", "blob",
            "persist", "count", "attributes", "alias", "username"})
    public static class Credential extends Structure {
        public int flags, type;
        public WString target, comment;
        public long timestamp;
        public int size;
        public Pointer blob;
        public int persist, count;
        public Pointer attributes;
        public WString alias, username;
        public Credential() {}
        public Credential(Pointer pointer) { super(pointer); read(); }
    }

    private static final class CredentialManager implements NativeCredentialStore.Vault {
        private final Windows api = Native.load("Advapi32", Windows.class);
        private static final int GENERIC = 1, LOCAL_MACHINE = 2, NOT_FOUND = 1168;

        CredentialManager() {
            var lib = NativeLibrary.getInstance("Advapi32");
            for (String name : new String[]{"CredReadW", "CredWriteW", "CredDeleteW", "CredFree"}) {
                lib.getFunction(name);
            }
        }

        private static WString target(String key) { return new WString("PanelWeft/" + key); }

        @Override public char[] read(String key) {
            var result = new PointerByReference();
            if (!api.CredReadW(target(key), GENERIC, 0, result)) {
                check(Native.getLastError() == NOT_FOUND);
                return null;
            }
            try {
                var credential = new Credential(result.getValue());
                return decode(credential.blob, credential.size);
            } finally {
                api.CredFree(result.getValue());
            }
        }

        @Override public void put(String key, char[] value) {
            try (var data = encode(value)) {
                try {
                    var credential = new Credential();
                    credential.type = GENERIC;
                    credential.target = target(key);
                    credential.username = new WString("PanelWeft");
                    credential.size = (int) data.size();
                    credential.blob = data;
                    credential.persist = LOCAL_MACHINE;
                    check(api.CredWriteW(credential, 0));
                } finally {
                    data.clear();
                }
            }
        }

        @Override public void remove(String key) {
            check(api.CredDeleteW(target(key), GENERIC, 0) || Native.getLastError() == NOT_FOUND);
        }
    }

    interface Foundation extends Library {
        Pointer CFDictionaryCreateMutable(Pointer allocator, long capacity, Pointer keys, Pointer values);
        void CFDictionarySetValue(Pointer dictionary, Pointer key, Pointer value);
        Pointer CFStringCreateWithCString(Pointer allocator, String text, int encoding);
        Pointer CFDataCreate(Pointer allocator, Pointer data, long count);
        long CFDataGetLength(Pointer data);
        Pointer CFDataGetBytePtr(Pointer data);
        void CFRelease(Pointer item);
    }

    interface Security extends Library {
        int SecItemCopyMatching(Pointer query, PointerByReference result);
        int SecItemAdd(Pointer values, PointerByReference result);
        int SecItemUpdate(Pointer query, Pointer values);
        int SecItemDelete(Pointer query);
    }

    private static final class Keychain implements NativeCredentialStore.Vault {
        private static final int NOT_FOUND = -25300, UTF8 = 0x08000100;
        private final NativeLibrary core = NativeLibrary.getInstance("CoreFoundation");
        private final NativeLibrary security = NativeLibrary.getInstance("Security");
        private final Foundation cf = Native.load("CoreFoundation", Foundation.class);
        private final Security api = Native.load("Security", Security.class);

        Keychain() {
            for (String name : new String[]{"SecItemCopyMatching", "SecItemAdd", "SecItemUpdate", "SecItemDelete"}) {
                security.getFunction(name);
            }
            // Verify that this build can resolve the required global symbols without touching a keychain.
            try (var probe = query("symbol-check")) {
                probe.requestData();
            }
        }

        private Pointer constant(String name) { return security.getGlobalVariableAddress(name).getPointer(0); }

        private final class Dictionary implements AutoCloseable {
            final Pointer ref = cf.CFDictionaryCreateMutable(null, 0,
                    core.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
                    core.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks"));
            void put(String key, Pointer value) {
                check(value != null);
                cf.CFDictionarySetValue(ref, constant(key), value);
            }
            void text(String key, String text) {
                Pointer value = cf.CFStringCreateWithCString(null, text, UTF8);
                try { put(key, value); } finally { if (value != null) cf.CFRelease(value); }
            }
            void requestData() {
                put("kSecReturnData", core.getGlobalVariableAddress("kCFBooleanTrue").getPointer(0));
            }
            @Override public void close() { cf.CFRelease(ref); }
        }

        private Dictionary query(String key) {
            var dict = new Dictionary();
            try {
                dict.put("kSecClass", constant("kSecClassGenericPassword"));
                dict.text("kSecAttrService", "org.panelweft.credentials");
                dict.text("kSecAttrAccount", key);
                return dict;
            } catch (RuntimeException | LinkageError failed) {
                dict.close();
                throw failed;
            }
        }

        @Override public char[] read(String key) {
            try (var query = query(key)) {
                query.requestData();
                var result = new PointerByReference();
                int status = api.SecItemCopyMatching(query.ref, result);
                if (status == NOT_FOUND) return null;
                check(status == 0 && result.getValue() != null);
                Pointer data = result.getValue();
                try {
                    return decode(cf.CFDataGetBytePtr(data), cf.CFDataGetLength(data));
                } finally {
                    cf.CFRelease(data);
                }
            }
        }

        @Override public void put(String key, char[] secret) {
            try (var query = query(key); var update = new Dictionary(); var bytes = encode(secret)) {
                Pointer data = cf.CFDataCreate(null, bytes, bytes.size());
                try {
                    update.put("kSecValueData", data);
                    int status = api.SecItemUpdate(query.ref, update.ref);
                    if (status == NOT_FOUND) {
                        query.put("kSecValueData", data);
                        status = api.SecItemAdd(query.ref, null);
                    }
                    check(status == 0);
                } finally {
                    if (data != null) cf.CFRelease(data);
                    bytes.clear();
                }
            }
        }

        @Override public void remove(String key) {
            try (var query = query(key)) {
                int status = api.SecItemDelete(query.ref);
                check(status == 0 || status == NOT_FOUND);
            }
        }
    }
}
