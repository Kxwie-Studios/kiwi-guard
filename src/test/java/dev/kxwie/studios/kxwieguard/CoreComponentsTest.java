package dev.kxwie.studios.kxwieguard;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusion;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.log.Logger;
import dev.kxwie.studios.kxwieguard.naming.dictionary.AggressiveDictionary;
import dev.kxwie.studios.kxwieguard.naming.dictionary.SimpleDictionary;
import dev.kxwie.studios.kxwieguard.polymorph.impl.DivMask;
import dev.kxwie.studios.kxwieguard.polymorph.impl.NegMask;
import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.utils.ASMUtils;
import dev.kxwie.studios.kxwieguard.utils.CryptUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.security.SecureRandom;

import static org.junit.jupiter.api.Assertions.*;

class CoreComponentsTest {

    @BeforeEach
    void resetState() {
        Context.resetGlobalState();
    }

    private static JClass stubClass(String internalName) {
        var node = new ClassNode();
        node.version = Opcodes.V21;
        node.access = Opcodes.ACC_PUBLIC;
        node.name = internalName;
        node.superName = "java/lang/Object";
        return new JClass(node);
    }

    @Test
    void exclusionSupportsMultipleInclusionsAndOverrides() {
        // Whitelist mode with two ! rules: only classes matching either inclusion stay included.
        Exclusions.RENAME_CLASS.addClass("!com/example/keep/*");
        Exclusions.RENAME_CLASS.addClass("!com/example/other/*");

        assertFalse(Exclusions.RENAME_CLASS.excluded(stubClass("com/example/keep/Foo")));
        assertFalse(Exclusions.RENAME_CLASS.excluded(stubClass("com/example/other/Bar")));
        assertTrue(Exclusions.RENAME_CLASS.excluded(stubClass("com/example/drop/Baz")));

        // Mixed exclusion + inclusion override: exclude package except one kept class.
        Exclusions.RENAME_CLASS.clear();
        Exclusions.RENAME_CLASS.addClass("com/example/api/*");
        Exclusions.RENAME_CLASS.addClass("!com/example/api/Internal");

        assertTrue(Exclusions.RENAME_CLASS.excluded(stubClass("com/example/api/PublicApi")));
        assertFalse(Exclusions.RENAME_CLASS.excluded(stubClass("com/example/api/Internal")));
        assertFalse(Exclusions.RENAME_CLASS.excluded(stubClass("com/example/impl/Worker")));
    }

    @Test
    void exclusionEqualsAndAliasesWork() {
        assertNotEquals(new Exclusion("com/foo/*"), new Exclusion("!com/foo/*"));
        assertEquals(Exclusions.RENAME_CLASS, Exclusions.fromKey("renameClass"));
        assertEquals(Exclusions.RENAME_CLASS, Exclusions.fromKey("renameClasses"));
        assertEquals(Exclusions.RENAME_FIELD, Exclusions.fromKey("renameFields"));
        assertEquals(Exclusions.RENAME_METHOD, Exclusions.fromKey("renameMethods"));
        assertEquals(Exclusions.STRING_ENCRYPTION, Exclusions.fromKey("encryptStrings"));
        assertEquals(Exclusions.CLEAN_DEAD_CODE, Exclusions.fromKey("cleanDeadCode"));
    }

    @Test
    void hierarchyCommonSuperClassHandlesInterfacesAndArrays() {
        var ctx = Context.newInstance();
        ctx.libraryLoader().loadLibraries(null);
        var h = ctx.hierarchy();

        assertEquals("java/util/List", h.commonSuperClass("java/util/List", "java/util/List"));
        assertEquals("java/util/List", h.commonSuperClass("java/util/ArrayList", "java/util/List"));
        assertEquals("java/util/List", h.commonSuperClass("java/util/List", "java/util/LinkedList"));
        assertEquals("java/lang/Object", h.commonSuperClass("java/util/List", "java/util/Set"));

        assertEquals("java/lang/Object", h.commonSuperClass("[I", "[J"));
        assertEquals("java/lang/Object", h.commonSuperClass("[I", "[[I"));
        assertEquals("[Ljava/lang/Object;", h.commonSuperClass("[[I", "[[[I"));
        assertEquals("[Ljava/lang/Object;", h.commonSuperClass("[Ljava/lang/String;", "[[Ljava/lang/String;"));
        assertEquals("[Ljava/lang/Object;", h.commonSuperClass("[Ljava/lang/String;", "[Ljava/lang/Integer;"));
        assertEquals("[I", h.commonSuperClass("[I", "[I"));
        assertEquals("java/lang/Object", h.commonSuperClass("com/nonexistent/A", "com/nonexistent/B"));
    }

    @Test
    void asmUtilsPreservesNegativeZero() {
        var posD = ASMUtils.pushDouble(0.0);
        var negD = ASMUtils.pushDouble(-0.0);
        assertInstanceOf(InsnNode.class, posD);
        assertEquals(Opcodes.DCONST_0, posD.getOpcode());
        assertInstanceOf(LdcInsnNode.class, negD);
        assertEquals(Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits((Double) ((LdcInsnNode) negD).cst));

        var posF = ASMUtils.pushFloat(0.0f);
        var negF = ASMUtils.pushFloat(-0.0f);
        assertInstanceOf(InsnNode.class, posF);
        assertEquals(Opcodes.FCONST_0, posF.getOpcode());
        assertInstanceOf(LdcInsnNode.class, negF);
        assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits((Float) ((LdcInsnNode) negF).cst));
    }

    @Test
    void cryptUtilsHandlesUtf8AndEdgeCases() {
        var key = CryptUtils.getKey().getEncoded();
        var iv = CryptUtils.getIv();
        var original = "KxwieGuard 日本語 ÄÖÜß — test";
        var encrypted = CryptUtils.encrypt(original, key, iv);
        assertEquals(original, CryptUtils.decrypt(encrypted, key, iv));

        int[] keys = CryptUtils.generateKeys(new SecureRandom(), 8, Integer.MAX_VALUE);
        assertEquals(8, keys.length);
        assertEquals("abc", CryptUtils.xor(CryptUtils.xor("abc", 17, new int[0], 5), 17, new int[0], 5));
    }

    @Test
    void dictionariesRejectEmptyAndOverloadProperly() {
        var ctx = Context.newInstance();
        assertThrows(IllegalArgumentException.class, () -> new SimpleDictionary(ctx, ""));
        assertThrows(IllegalArgumentException.class, () -> new AggressiveDictionary(ctx, ""));

        var owner = stubClass("app/Sample");
        owner.createMethod(Opcodes.ACC_PUBLIC, "a", "()V");

        var aggressive = new AggressiveDictionary(ctx, "ab");
        // Same name 'a' is allowed for a different descriptor, rejected for identical descriptor.
        assertEquals("a", aggressive.newMethodName(owner, "(I)V"));
        assertEquals("b", aggressive.newMethodName(owner, "()V"));
    }

    @Test
    void polymorphMasksAvoidDivideByZeroAndInvertNeg() {
        var div = new DivMask();
        assertThrows(IllegalArgumentException.class, () -> div.ofValue(0));
        for (int i = 0; i < 100; i++) {
            div.ofRandomValue(5);
            assertDoesNotThrow(() -> div.apply(100));
        }

        var neg = new NegMask();
        assertEquals(42, neg.apply(neg.applyInverse(42)));
        assertEquals(-999, neg.apply(neg.applyInverse(-999)));
    }

    @Test
    void loggerHandlesLiteralPercentSigns() {
        assertDoesNotThrow(() -> Logger.info("100% complete %s %d without args"));
        assertDoesNotThrow(() -> Logger.warn("path C:/tmp/%20/file.jar"));
    }

    @Test
    void updateCheckerParsesValidAndInvalidReleaseJson() {
        assertEquals("v1.0.0", UpdateChecker.parseReleaseTag("{\"tag_name\":\"v1.0.0\"}"));
        assertNull(UpdateChecker.parseReleaseTag("{}"));
        assertNull(UpdateChecker.parseReleaseTag("[]"));
    }
}
