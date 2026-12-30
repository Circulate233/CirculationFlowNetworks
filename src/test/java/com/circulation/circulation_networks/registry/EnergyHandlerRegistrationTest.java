package com.circulation.circulation_networks.registry;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.IInteraction;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.api.hub.IHubPlugin;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.energy.handler.AE2BackendHandler;
import com.circulation.circulation_networks.energy.handler.AE2Handler;
import com.circulation.circulation_networks.energy.handler.EIOBackendHandler;
import com.circulation.circulation_networks.energy.handler.EIOHandler;
import com.circulation.circulation_networks.energy.handler.EUHandler;
import com.circulation.circulation_networks.energy.handler.FEHandler;
import com.circulation.circulation_networks.energy.handler.MEKHandler;
import com.circulation.circulation_networks.energy.handler.MMCEHandler;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EnergyHandlerRegistrationTest {

    @Test
    void legacyBinaryClassIsRejectedDuringRegistration() {
        Class<? extends IEnergyHandler> legacy = generateHandler("getNumericType",
            "canExtractInt", "receiveLong", "extractBig");
        IEnergyHandlerManager manager = mock(IEnergyHandlerManager.class);
        doReturn(legacy).when(manager).getEnergyHandlerClass();

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> RegistryEnergyHandler.registerEnergyHandler(manager));

        assertTrue(failure.getMessage().contains(legacy.getName()));
        assertTrue(failure.getMessage().contains("getNumericType("));
        assertTrue(failure.getMessage().contains("canExtractInt("));
        assertTrue(failure.getMessage().contains("receiveLong("));
        assertTrue(failure.getMessage().contains("extractBig("));
        assertTrue(failure.getMessage().contains("Update the energy integration"));
        verify(manager).getEnergyHandlerClass();
        verifyNoMoreInteractions(manager);
    }

    @Test
    void validBinaryClassIsAcceptedWithoutConstructingAnInstance() {
        Class<? extends IEnergyHandler> handler = generateHandler();
        assertEquals(0, handler.getDeclaredConstructors().length);
        assertDoesNotThrow(() -> RegistryEnergyHandler.validateEnergyHandlerClass(handler));
    }

    /**
     * Models an older binary directly. A Java source class compiled against the current interface
     * cannot omit any of its abstract methods unless it is itself abstract.
     */
    private static Class<? extends IEnergyHandler> generateHandler(String... missingMethods) {
        String name = "com/circulation/circulation_networks/registry/BinaryEnergyHandler";
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null,
            "java/lang/Object", new String[]{Type.getInternalName(IEnergyHandler.class)});
        for (Method method : IEnergyHandler.class.getMethods()) {
            if (!Modifier.isAbstract(method.getModifiers())
                || Arrays.asList(missingMethods).contains(method.getName())) {
                continue;
            }
            MethodVisitor body = writer.visitMethod(Opcodes.ACC_PUBLIC, method.getName(),
                Type.getMethodDescriptor(method), null, null);
            body.visitCode();
            body.visitInsn(Opcodes.ACONST_NULL);
            body.visitInsn(Opcodes.ATHROW);
            body.visitMaxs(0, 0);
            body.visitEnd();
        }
        writer.visitEnd();
        byte[] bytes = writer.toByteArray();
        return new ClassLoader(IEnergyHandler.class.getClassLoader()) {
            Class<?> defineHandler() {
                return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
            }
        }.defineHandler().asSubclass(IEnergyHandler.class);
    }

    @Test
    void brokenItemProbeDoesNotHideAnotherManagerOrBlacklistTheFirstOne() {
        var first = mock(IEnergyHandlerManager.class);
        var fallback = mock(IEnergyHandlerManager.class);
        var stack = net.minecraft.item.ItemStack.EMPTY;
        var managers = new IEnergyHandlerManager[]{first, fallback};
        when(first.isAvailable(stack)).thenThrow(new IllegalStateException("bad capability")).thenReturn(true);
        when(fallback.isAvailable(stack)).thenReturn(true);
        assertSame(fallback, RegistryEnergyHandler.selectItemManager(stack, managers));
        assertSame(first, RegistryEnergyHandler.selectItemManager(stack, managers));
        verify(first, times(2)).isAvailable(stack);
        verify(fallback).isAvailable(stack);
    }

    @Test
    void allBuiltInEndpointsAndBackendsImplementTheCompleteContract() {
        for (Class<?> handler : new Class<?>[]{FEHandler.class, EUHandler.class, MEKHandler.class,
            MMCEHandler.class, EIOHandler.class, EIOBackendHandler.class, AE2Handler.class, AE2BackendHandler.class}) {
            RegistryEnergyHandler.validateEnergyHandlerClass(handler);
        }
    }

    @Test
    void publicSignaturesDoNotExposeManagerStateOrConcreteHubTypes() {
        for (Class<?> api : new Class<?>[]{API.class, CFNBlockEntityEx.class, IGrid.class, IInteraction.class,
            IEnergyHandler.class, IEnergyHandlerManager.class, IHubNode.class, IHubPlugin.class, HubMetadata.class}) {
            for (Method method : api.getMethods()) {
                String signature = method.toGenericString();
                assertFalse(signature.contains("circulation_networks.manager."), signature);
                assertFalse(signature.contains("circulation_networks.network.nodes."), signature);
                assertFalse(signature.contains("circulation_networks.network.hub."), signature);
            }
        }
    }
}
