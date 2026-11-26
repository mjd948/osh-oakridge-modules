package com.botts.impl.system.lane.helpers;

import org.sensorhub.api.module.IModule;

/** Lets tests in other packages ask the supervisor whether it would act on a member. */
public final class RpmRecoverySupervisorProbe {

    private RpmRecoverySupervisorProbe() {
    }

    public static boolean needsRecovery(IModule<?> module) {
        return RpmRecoverySupervisor.needsRecovery(module);
    }
}
