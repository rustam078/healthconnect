package in.healthconnect.ai;

import in.healthconnect.ai.tool.repository.AiToolRepository;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;

// Test helper: no-op AiToolRepository. findByNameAndEnabledTrue -> empty, isliye SELECT ki schema-derived
// match-type null aati hai aur step ke manual valueType pe fall back ho jaata (purana test behaviour same).
public final class TestStubs {

    private TestStubs() {
    }

    public static AiToolRepository noOpTools() {
        return (AiToolRepository) Proxy.newProxyInstance(
                AiToolRepository.class.getClassLoader(),
                new Class<?>[]{AiToolRepository.class},
                (proxy, method, args) -> {
                    Class<?> ret = method.getReturnType();
                    if (ret == Optional.class) {
                        return Optional.empty();
                    }
                    if (ret == List.class) {
                        return List.of();
                    }
                    return null;
                });
    }
}
