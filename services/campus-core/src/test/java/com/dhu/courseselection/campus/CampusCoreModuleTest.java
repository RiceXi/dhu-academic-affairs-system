package com.dhu.courseselection.campus;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class CampusCoreModuleTest {

    @Test
    void verifiesApplicationModules() {
        ApplicationModules.of(CampusCoreApplication.class).verify();
    }
}
