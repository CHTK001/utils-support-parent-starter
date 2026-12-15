package com.chua.common.support.osgi;

import com.chua.common.support.spi.resolver.OsgiServiceResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OSGi 启动器持有者门户测试：按 id 存储、同一 id 只允许一个实例、
 * 无参入口回落 default、ServiceProvider 只集成默认实例。
 *
 * <p>替身只替换框架本体（FakeLauncher 是手写内存实现），
 * 被测对象是持有者与解析器的真实逻辑，不 mock 产品代码。</p>
 */
class OsgiLauncherHolderTest {

    @BeforeEach
    void setUp() {
        OsgiLauncherHolder.clearAll();
    }

    @AfterEach
    void tearDown() {
        OsgiLauncherHolder.clearAll();
    }

    @Test
    void blankIdFallsBackToDefaultInstance() {
        FakeLauncher launcher = new FakeLauncher(null, true);
        OsgiLauncherHolder.register(launcher);
        assertEquals(OsgiLauncher.DEFAULT_ID, launcher.getId());
        assertSame(launcher, OsgiLauncherHolder.getInstance());
        assertSame(launcher, OsgiLauncherHolder.get(null));
        assertSame(launcher, OsgiLauncherHolder.get("  "));
        assertSame(launcher, OsgiLauncherHolder.requireInstance());
        assertTrue(OsgiLauncherHolder.isActive());
        assertTrue(OsgiLauncherHolder.ids().contains(OsgiLauncher.DEFAULT_ID));
        assertEquals(1, OsgiLauncherHolder.getAll().size());
    }

    @Test
    void legacySetInstanceRegistersByOwnId() {
        FakeLauncher launcher = new FakeLauncher("default", true);
        OsgiLauncherHolder.setInstance(launcher);
        assertSame(launcher, OsgiLauncherHolder.getInstance());
    }

    @Test
    void sameIdSecondInstanceRejected() {
        FakeLauncher first = new FakeLauncher("tenant-a", true);
        FakeLauncher second = new FakeLauncher("tenant-a", true);
        OsgiLauncherHolder.register(first);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> OsgiLauncherHolder.register(second));
        assertTrue(thrown.getMessage().contains("tenant-a"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("只允许创建一个实例"), thrown.getMessage());
        assertSame(first, OsgiLauncherHolder.get("tenant-a"));
        // 显式按 id 登记同样拒绝覆盖
        assertThrows(IllegalStateException.class, () -> OsgiLauncherHolder.set("tenant-a", second));
        assertSame(first, OsgiLauncherHolder.get("tenant-a"));
    }

    @Test
    void sameInstanceReRegisterIsIdempotent() {
        FakeLauncher launcher = new FakeLauncher("tenant-a", true);
        OsgiLauncherHolder.register(launcher);
        OsgiLauncherHolder.register(launcher);
        assertSame(launcher, OsgiLauncherHolder.get("tenant-a"));
        assertEquals(1, OsgiLauncherHolder.getAll().size());
    }

    @Test
    void distinctIdsCoexistAndDefaultAbsent() {
        FakeLauncher a = new FakeLauncher("tenant-a", true);
        FakeLauncher b = new FakeLauncher("tenant-b", false);
        OsgiLauncherHolder.register(a);
        OsgiLauncherHolder.register(b);
        assertSame(a, OsgiLauncherHolder.get("tenant-a"));
        assertSame(b, OsgiLauncherHolder.get("tenant-b"));
        assertNull(OsgiLauncherHolder.getInstance());
        assertThrows(IllegalStateException.class, OsgiLauncherHolder::requireInstance);
        assertTrue(OsgiLauncherHolder.isActive("tenant-a"));
        assertFalse(OsgiLauncherHolder.isActive("tenant-b"));
        assertEquals(2, OsgiLauncherHolder.getAll().size());
    }

    @Test
    void clearByIdentityOnlyRemovesOwningInstance() {
        FakeLauncher owner = new FakeLauncher("tenant-a", true);
        FakeLauncher other = new FakeLauncher("tenant-a", true);
        OsgiLauncherHolder.register(owner);
        assertFalse(OsgiLauncherHolder.clear("tenant-a", other));
        assertSame(owner, OsgiLauncherHolder.get("tenant-a"));
        assertTrue(OsgiLauncherHolder.clear("tenant-a", owner));
        assertNull(OsgiLauncherHolder.get("tenant-a"));
    }

    @Test
    void clearingOneIdKeepsOtherIds() {
        FakeLauncher a = new FakeLauncher("tenant-a", true);
        FakeLauncher b = new FakeLauncher("tenant-b", true);
        OsgiLauncherHolder.register(a);
        OsgiLauncherHolder.register(b);
        OsgiLauncherHolder.clear("tenant-a");
        assertNull(OsgiLauncherHolder.get("tenant-a"));
        assertSame(b, OsgiLauncherHolder.get("tenant-b"));
    }

    @Test
    void resolverIntegratesOnlyDefaultInstance() {
        Runnable defaultService = () -> { };
        Runnable otherService = () -> { };
        FakeLauncher defaultLauncher = new FakeLauncher("default", true);
        defaultLauncher.services.put(Runnable.class, List.of(defaultService));
        FakeLauncher otherLauncher = new FakeLauncher("tenant-b", true);
        otherLauncher.services.put(Runnable.class, List.of(otherService));
        OsgiLauncherHolder.register(defaultLauncher);
        OsgiLauncherHolder.register(otherLauncher);

        OsgiServiceResolver resolver = new OsgiServiceResolver();
        assertEquals(OsgiLauncher.DEFAULT_ID, resolver.getId());
        var definitions = resolver.resolve(Runnable.class, null);
        assertEquals(1, definitions.size());
        assertSame(defaultService, definitions.getFirst().getObj());

        // 显式构造非默认解析器只读对应实例（宿主显式装配才用）
        var otherDefinitions = new OsgiServiceResolver("tenant-b").resolve(Runnable.class, null);
        assertEquals(1, otherDefinitions.size());
        assertSame(otherService, otherDefinitions.getFirst().getObj());

        // 默认实例清除后默认解析器为空，非默认实例不受影响
        OsgiLauncherHolder.clear();
        assertTrue(new OsgiServiceResolver().resolve(Runnable.class, null).isEmpty());
        assertSame(otherLauncher, OsgiLauncherHolder.get("tenant-b"));
    }

    @Test
    void resolverUsesSpiAliases() {
        AnnotatedGreeter greeter = new AnnotatedGreeter();
        FakeLauncher launcher = new FakeLauncher("default", true);
        launcher.services.put(GreeterLike.class, List.of(greeter));
        OsgiLauncherHolder.register(launcher);
        var definitions = new OsgiServiceResolver().resolve(GreeterLike.class, null);
        List<String> names = definitions.stream().map(d -> d.getName().toUpperCase()).toList();
        assertTrue(names.contains("HELLO"), names.toString());
        assertTrue(names.contains("GREET"), names.toString());
        assertTrue(names.contains(AnnotatedGreeter.class.getName().toUpperCase()), names.toString());
        assertEquals(3, definitions.size());
        assertTrue(definitions.stream().allMatch(d -> d.getObj() == greeter));
    }

    /**
     * 解析器命名测试用的带 @Spi 接口与实现（只替换框架本体，不 mock 解析逻辑）。
     */
    interface GreeterLike {
    }

    @com.chua.common.support.spi.annotations.Spi({"hello", "greet"})
    static class AnnotatedGreeter implements GreeterLike {
    }

    /**
     * 手写启动器替身：id + 内存服务表，只替代框架本体。
     */
    static class FakeLauncher implements OsgiLauncher {

        private final String id;
        private boolean active;
        final Map<Class<?>, List<?>> services = new HashMap<>();

        FakeLauncher(String id, boolean active) {
            this.id = OsgiLauncher.normalizeId(id);
            this.active = active;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public boolean isActive() {
            return active;
        }

        @Override
        public void start(Map<String, String> config) {
            active = true;
        }

        @Override
        public void stop() {
            active = false;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> getServices(Class<T> type) {
            List<?> found = services.get(type);
            return found == null ? List.of() : (List<T>) found;
        }

        @Override
        public <T> T getService(Class<T> type) {
            List<T> found = getServices(type);
            return found.isEmpty() ? null : found.getFirst();
        }

        @Override
        public void releaseServices(Class<?> type) {
        }

        @Override
        public void releaseAllServices() {
        }

        @Override
        public List<OsgiBundle> getBundles() {
            return List.of();
        }

        @Override
        public List<String> getRegisteredServiceTypes() {
            return List.of();
        }

        @Override
        public List<OsgiServiceDescriptor> getServiceDescriptors() {
            return List.of();
        }

        @Override
        public OsgiBundle installBundle(String url) {
            return null;
        }

        @Override
        public OsgiBundle updateBundle(String bundleSymbolicName, String url) {
            return null;
        }

        @Override
        public boolean uninstallBundle(String bundleSymbolicName) {
            return false;
        }

        @Override
        public OsgiBundle getBundle(String symbolicName) {
            return null;
        }

        @Override
        public OsgiBundle getBundle(long bundleId) {
            return null;
        }

        @Override
        public List<OsgiBundle> getBundlesByLocation(String location) {
            return new ArrayList<>();
        }

        @Override
        public List<OsgiBundle> getBundlesByState(String state) {
            return new ArrayList<>();
        }

        @Override
        public List<OsgiBundle> getActiveBundles() {
            return new ArrayList<>();
        }

        @Override
        public long getBundleCount() {
            return 0L;
        }

        @Override
        public Map<String, Object> getFrameworkStats() {
            Map<String, Object> stats = new HashMap<>();
            stats.put("id", id);
            stats.put("active", active);
            return stats;
        }

        @Override
        public boolean isAutoStartInstalledBundles() {
            return true;
        }

        @Override
        public void setAutoStartInstalledBundles(boolean autoStart) {
        }
    }
}
