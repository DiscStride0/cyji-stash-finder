package com.cyji.stashfinder;

import com.cyji.stashfinder.modules.CyjiStashFinder;
import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.slf4j.Logger;

public class CyjiStashFinderAddon extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();

    @Override
    public void onInitialize() {
        LOG.info("Cyji Stash Finder - Made by cyji");
        Modules.get().add(new CyjiStashFinder());
    }

    @Override
    public String getPackage() {
        return "com.cyji.stashfinder";
    }
}
