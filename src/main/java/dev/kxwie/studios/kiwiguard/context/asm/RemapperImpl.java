package dev.kxwie.studios.kiwiguard.context.asm;

import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.utils.MemberUtils;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.Remapper;

public class RemapperImpl extends Remapper {
    public RemapperImpl() {
        super(Opcodes.ASM9);
    }

    @Override
    public String map(String internalName) {
        if(Mappings.CLASS.containsOld(internalName)) {
            return super.map(Mappings.CLASS.retrieve(internalName).value());
        }
        return super.map(internalName);
    }

    @Override
    public String mapMethodName(String owner, String name, String descriptor) {
        var id = MemberUtils.fullMethod(owner, name, descriptor);
        if(Mappings.METHOD.containsOld(id)) {
            return super.mapMethodName(owner, Mappings.METHOD.retrieve(id).value(), descriptor);
        }
        return super.mapMethodName(owner, name, descriptor);
    }

    @Override
    public String mapFieldName(String owner, String name, String descriptor) {
        var id = MemberUtils.fullField(owner, name, descriptor);
        if(Mappings.FIELD.containsOld(id)) {
            return super.mapFieldName(owner, Mappings.FIELD.retrieve(id).value(), descriptor);
        }
        return super.mapFieldName(owner, name, descriptor);
    }

    @Override
    public String mapRecordComponentName(String owner, String name, String descriptor) {
        return mapFieldName(owner, name, descriptor);
    }
}
