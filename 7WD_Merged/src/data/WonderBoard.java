package data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class WonderBoard {

    private final String boardName;
    private final String side;
    private final ResourceType startingResource;
    private final List<WonderStage> stages = new ArrayList<>();

    public WonderBoard(String boardName, String side, ResourceType startingResource) {
        this.boardName = boardName;
        this.side = side;
        this.startingResource = startingResource;
    }

    public void addStage(WonderStage stage) {
        stages.add(stage);
    }

    public String getBoardName() { return boardName; }
    public String getSide() { return side; }
    public ResourceType getStartingResource() { return startingResource; }
    public List<WonderStage> getStages() { return Collections.unmodifiableList(stages); }
}