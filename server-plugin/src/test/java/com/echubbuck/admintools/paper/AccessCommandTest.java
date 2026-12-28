package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.PermissionNodes;
import org.bukkit.command.Command;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AccessCommandTest {
    @Test void onlyOperatorsCanChangeOfflineGrants(@TempDir Path dir) {
        try (var f = new ViewerFixture()) {
            var permissions = new PaperPermissionManager(dir.resolve("permissions.json"));
            when(f.plugin.permissions()).thenReturn(permissions);
            var router = new AdminCommandRouter(f.plugin);
            var command = mock(Command.class);
            when(command.getName()).thenReturn("adminaccess");
            var admin = f.player("Admin");
            UUID id = UUID.randomUUID();
            String[] args = {"grant", id.toString(), PermissionNodes.INVSEE_EDIT};
            router.onCommand(admin, command, "adminaccess", args);
            assertTrue(permissions.permissionsFor(id).isEmpty());
            when(admin.isOp()).thenReturn(true);
            router.onCommand(admin, command, "adminaccess", args);
            var target = f.player("Returning");
            when(target.getUniqueId()).thenReturn(id);
            assertTrue(permissions.canUse(target, PermissionNodes.INVSEE_EDIT));
            args[0] = "remove";
            router.onCommand(admin, command, "adminaccess", args);
            assertFalse(permissions.canUse(target, PermissionNodes.INVSEE_EDIT));
        }
    }
}
