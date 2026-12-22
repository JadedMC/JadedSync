/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync;

import net.jadedmc.jadedsync.api.JadedSyncProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class JadedSyncVelocityProviderTest {
    @Test
    void pluginExposesThePlatformNeutralProviderContract() {
        assertTrue(JadedSyncProvider.class.isAssignableFrom(JadedSyncVelocityPlugin.class));
    }
}
