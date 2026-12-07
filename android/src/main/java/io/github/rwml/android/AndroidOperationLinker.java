package io.github.rwml.android;

import kim.der.relaycn.asm.api.annotation.Operation;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.ConcurrentHashMap;

/** Resolves ASM Framework operation handles through the calling class's lookup on ART. */
public final class AndroidOperationLinker {
    private static final String FRAMEWORK = Type.getInternalName(Operation.class);
    private static final String LINKER = Type.getInternalName(AndroidOperationLinker.class);
    private static final String OPERATION = "L" + FRAMEWORK + ";";
    private static final String LOOKUP = "Ljava/lang/invoke/MethodHandles$Lookup;";
    private static final String FACTORY = "(" + LOOKUP + "ILjava/lang/Class;Ljava/lang/String;Ljava/lang/String;)" + OPERATION;
    private static final ConcurrentHashMap<Link, Operation<?>> operations = new ConcurrentHashMap<>();

    private AndroidOperationLinker() { }

    static byte[] rewrite(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                        String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    @Override public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap,
                                                                  Object... arguments) {
                        if (!descriptor.equals("()" + OPERATION) || !bootstrap.getOwner().equals(FRAMEWORK)
                            || !bootstrap.getName().equals("bootstrap") || arguments.length != 1
                            || !(arguments[0] instanceof Handle target)) {
                            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
                            return;
                        }
                        // Some ART builds return a handle with an uninitialized MethodType from this
                        // bootstrap. An ordinary lookup also retains private/super access semantics.
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup",
                            "()" + LOOKUP, false);
                        super.visitLdcInsn(target.getTag());
                        super.visitLdcInsn(Type.getObjectType(target.getOwner()));
                        super.visitLdcInsn(target.getName());
                        super.visitLdcInsn(target.getDesc());
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, LINKER, "resolve", FACTORY, false);
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    public static Operation<?> resolve(MethodHandles.Lookup lookup, int kind, Class<?> owner, String name,
                                       String descriptor) {
        Link link = new Link(lookup.lookupClass(), kind, owner, name, descriptor);
        return operations.computeIfAbsent(link, key -> {
            try {
                return new Operation<>(key.handle(lookup));
            } catch (ReflectiveOperationException failure) {
                throw new BootstrapMethodError("Cannot link the original Android operation " + key, failure);
            }
        });
    }

    private record Link(Class<?> caller, int kind, Class<?> owner, String name, String descriptor) {
        MethodHandle handle(MethodHandles.Lookup lookup) throws ReflectiveOperationException {
            ClassLoader loader = caller.getClassLoader();
            if (kind >= Opcodes.H_GETFIELD && kind <= Opcodes.H_PUTSTATIC) {
                Class<?> fieldType = MethodType.fromMethodDescriptorString("()" + descriptor, loader).returnType();
                return switch (kind) {
                    case Opcodes.H_GETFIELD -> lookup.findGetter(owner, name, fieldType);
                    case Opcodes.H_GETSTATIC -> lookup.findStaticGetter(owner, name, fieldType);
                    case Opcodes.H_PUTFIELD -> lookup.findSetter(owner, name, fieldType);
                    default -> lookup.findStaticSetter(owner, name, fieldType);
                };
            }
            MethodType type = MethodType.fromMethodDescriptorString(descriptor, loader);
            return switch (kind) {
                case Opcodes.H_INVOKEVIRTUAL, Opcodes.H_INVOKEINTERFACE -> lookup.findVirtual(owner, name, type);
                case Opcodes.H_INVOKESTATIC -> lookup.findStatic(owner, name, type);
                case Opcodes.H_INVOKESPECIAL -> lookup.findSpecial(owner, name, type, caller);
                case Opcodes.H_NEWINVOKESPECIAL -> lookup.findConstructor(owner, type);
                default -> throw new IllegalArgumentException("Unsupported method handle kind: " + kind);
            };
        }
    }
}
