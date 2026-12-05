
package data;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public class ResourceProduction {

    private final Map<ResourceType, Integer> fixedProduction;
    private final Set<ResourceType> flexibleProduction;
    private final boolean tradable;

    public ResourceProduction(
            Map<ResourceType, Integer> fixedProduction,
            Set<ResourceType> flexibleProduction,
            boolean tradable) {

        EnumMap<ResourceType, Integer> production =
                new EnumMap<>(ResourceType.class);

        production.putAll(fixedProduction);

        this.fixedProduction = Collections.unmodifiableMap(production);

        this.flexibleProduction = Collections.unmodifiableSet(
                flexibleProduction.isEmpty()
                        ? Set.of()
                        : EnumSet.copyOf(flexibleProduction)
        );

        this.tradable = tradable;
    }

    public Map<ResourceType, Integer> getFixedProduction() {
        return fixedProduction;
    }

    public Set<ResourceType> getFlexibleProduction() {
        return flexibleProduction;
    }

    public boolean hasFlexibleProduction() {
        return !flexibleProduction.isEmpty();
    }

    public boolean isTradable() {
        return tradable;
    }
}
