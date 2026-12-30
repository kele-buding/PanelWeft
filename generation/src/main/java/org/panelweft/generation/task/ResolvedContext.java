package org.panelweft.generation.task;

import java.util.List;

import org.panelweft.api.Detail;
import org.panelweft.api.Link;
import org.panelweft.api.ServiceSetting;
import org.panelweft.generation.provider.ProbeView;

/** Freshly resolved, generation-ready context; not persisted and carries no secret. */
record ResolvedContext(Detail shot, List<Link> selectedLinks, List<Detail> selectedDetails,
                       PromptDraft prompt, ServiceSetting setting, ProbeView capability) {}
