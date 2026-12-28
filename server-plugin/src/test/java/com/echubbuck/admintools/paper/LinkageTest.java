package com.echubbuck.admintools.paper;

import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.*;

// Also check references on paths that require a fully bootstrapped server,
// notably the item registry and JavaPlugin.onEnable.
class LinkageTest {
    @Test
    void packagedClassesLinkToThisApi() throws Exception {
        boolean spigot = System.getProperty("platform").startsWith("Spigot");
        Path file = Path.of(PaperAdminToolsPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ClassLoader loader = PaperAdminToolsPlugin.class.getClassLoader();
        try (var jar = new JarFile(file.toFile())) {
            try (var yaml = jar.getInputStream(jar.getJarEntry("plugin.yml"))) {
                var description = new org.bukkit.plugin.PluginDescriptionFile(yaml);
                assertEquals("26.2", description.getAPIVersion());
                assertEquals(PaperAdminToolsPlugin.class.getName(), description.getMain());
                assertEquals(java.util.Set.of("admintools", "adminaccess", "invsee", "endersee",
                        "adminitem", "itemtrace", "containertrace"), description.getCommands().keySet());
                if (System.getProperty("platform").startsWith("Folia")) {
                    assertEquals(true, description.getClass().getMethod("isFoliaSupported").invoke(description));
                }
            }
            assertNotNull(jar.getEntry("com/google/gson/Gson.class"));
            assertNotNull(jar.getEntry("com/echubbuck/admintools/paper/FoliaPlatform.class"));
            for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                if (entry.getName().startsWith("com/google/gson/")) continue;
                assertTrue(entry.getName().startsWith("com/echubbuck/admintools/"), entry.getName());
                if (spigot && entry.getName().contains("/FoliaPlatform")) continue;
                var model = ClassFile.of().parse(jar.getInputStream(entry).readAllBytes());
                assertEquals(69, model.majorVersion());
                for (var constant : model.constantPool()) {
                    if (!(constant instanceof MemberRefEntry ref)) continue;
                    String owner = ref.owner().asInternalName().replace('/', '.');
                    if (!owner.startsWith("org.bukkit.") && !owner.startsWith("io.papermc.")) continue;
                    Class<?> type = Class.forName(owner, false, loader);
                    String name = ref.name().stringValue();
                    String descriptor = ref.type().stringValue();
                    if (ref instanceof FieldRefEntry) {
                        assertEquals(descriptor, type.getField(name).getType().descriptorString());
                    } else if (name.equals("<init>")) {
                        type.getDeclaredConstructor(MethodType.fromMethodDescriptorString(descriptor, loader).parameterArray());
                    } else {
                        var expected = MethodType.fromMethodDescriptorString(descriptor, loader);
                        assertTrue(java.util.stream.Stream.concat(Arrays.stream(type.getMethods()), Arrays.stream(Object.class.getMethods())).anyMatch(method -> method.getName().equals(name)
                            && MethodType.methodType(method.getReturnType(), method.getParameterTypes()).equals(expected)),
                            owner + "." + name + descriptor);
                    }
                }
            }
        }
    }
}
