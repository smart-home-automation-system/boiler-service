package cloud.cholewa.boiler.infrastructure.error;

import cloud.cholewa.commons.error.model.ErrorId;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

//The causes of a read of the history of the furnace (HAS-574) the API refuses. Their names are the codes of the answer
//(ErrorId.codeOf) - wire contract for the dashboard (HAS-575); pinned by FurnaceErrorTest
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum FurnaceError implements ErrorId {

    //from after to, or more days than the read may take
    INVALID_PERIOD("Invalid period");

    private final String description;
}
