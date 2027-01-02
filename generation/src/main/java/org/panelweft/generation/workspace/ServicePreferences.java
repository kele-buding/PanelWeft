package org.panelweft.generation.workspace;

import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;

/** Optional host-owned defaults, committed in the same revision as PI-22 settings. */
public interface ServicePreferences extends PlatformService {
    Parameters DEFAULTS = new Parameters(1, 1024, 1024, null);

    CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting, Parameters parameters);

    /** Cache of the last platform read or notification. Never use as authorization. */
    Parameters defaults(ServiceSetting setting);
    String settingsWarning();
}
