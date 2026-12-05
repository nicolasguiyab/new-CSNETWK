package data;

import java.util.Collections;
import java.util.Map;

public class WonderStage {

    private final int stageIndex;
    private final Map<ResourceType, Integer> resourceCost;
    private final String effectText;

    public WonderStage(int stageIndex, Map<ResourceType, Integer> resourceCost, String effectText) {
        this.stageIndex = stageIndex;
        this.resourceCost = Collections.unmodifiableMap(resourceCost);
        this.effectText = effectText;
    }

    public int getStageIndex() { return stageIndex; }
    public Map<ResourceType, Integer> getResourceCost() { return resourceCost; }
    public String getEffectText() { return effectText; }
}