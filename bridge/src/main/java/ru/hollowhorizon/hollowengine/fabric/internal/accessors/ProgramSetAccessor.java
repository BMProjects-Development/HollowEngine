package ru.hollowhorizon.hollowengine.fabric.internal.accessors;

import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import net.irisshaders.iris.shaderpack.properties.ShaderProperties;

import java.util.Map;

public interface ProgramSetAccessor {
    ProgramSet hollowengine$copy(Map<String, String> files);
    Map<ProgramId, ProgramSource> hollowengine$programs();
    ShaderProperties hollowengine$properties();
    ProgramDirectives hollowengine$materialDirectives(ProgramDirectives original);
}
