package io.github.endercat.freesize;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ModuleConfigState {
    public final ModuleConfig globalConfig;
    public final List<AppRule> appRules;
    public final ActiveConfigState activeState;

    public ModuleConfigState(
            ModuleConfig globalConfig, List<AppRule> appRules, ActiveConfigState activeState) {
        this.globalConfig = globalConfig != null ? globalConfig : ModuleConfig.defaultConfig();
        this.appRules = Collections.unmodifiableList(new ArrayList<>(
                appRules != null ? appRules : Collections.emptyList()));
        this.activeState = activeState != null ? activeState : ActiveConfigState.defaultState();
    }
}
