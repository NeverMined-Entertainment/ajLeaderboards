import org.junit.Test;
import us.ajg0702.leaderboards.custom.AntiBoostManager;

import java.util.UUID;

import static org.junit.Assert.*;

public class AntiBoostTest {

    @Test
    public void testKillAntiFarm() {
        AntiBoostManager mgr = new AntiBoostManager(null);
        UUID killer = UUID.randomUUID();
        UUID victimA = UUID.randomUUID();
        UUID victimB = UUID.randomUUID();
        long t = 1_000_000L;

        // Same IP blocked
        assertFalse(mgr.evaluateAndRecordKill(killer, victimA, "1.2.3.4", "1.2.3.4", 4, t, "K", "A"));
        assertEquals(0L, mgr.getValidKills(killer));

        // Legitimate kill accepted
        assertTrue(mgr.evaluateAndRecordKill(killer, victimA, "1.2.3.4", "5.6.7.8", 4, t, "K", "A"));
        assertEquals(1L, mgr.getValidKills(killer));

        // Immediate repeat kill on same victim blocked by 5-min cooldown
        assertFalse(mgr.evaluateAndRecordKill(killer, victimA, "1.2.3.4", "5.6.7.8", 4, t + 60_000L, "K", "A"));
        assertEquals(1L, mgr.getValidKills(killer));

        // Different victim allowed immediately
        assertTrue(mgr.evaluateAndRecordKill(killer, victimB, "1.2.3.4", "9.9.9.9", 4, t + 60_000L, "K", "B"));
        assertEquals(2L, mgr.getValidKills(killer));

        // Ping-pong: victimB kills killer within 2 minutes -> blocked!
        assertFalse(mgr.evaluateAndRecordKill(victimB, killer, "9.9.9.9", "1.2.3.4", 4, t + 90_000L, "B", "K"));
        assertEquals(0L, mgr.getValidKills(victimB));

        // Repeat kills of victimA after cooldown up to hourly cap (3 total per hour)
        assertTrue(mgr.evaluateAndRecordKill(killer, victimA, "1.2.3.4", "5.6.7.8", 4, t + 310_000L, "K", "A"));
        assertTrue(mgr.evaluateAndRecordKill(killer, victimA, "1.2.3.4", "5.6.7.8", 4, t + 620_000L, "K", "A"));
        // 4th kill of victimA within 1 hour blocked!
        assertFalse(mgr.evaluateAndRecordKill(killer, victimA, "1.2.3.4", "5.6.7.8", 4, t + 930_000L, "K", "A"));
        assertEquals(4L, mgr.getValidKills(killer));
    }

    @Test
    public void testActivityAntiAfkAndAntiCameraMod() {
        AntiBoostManager mgr = new AntiBoostManager(null);
        UUID player = UUID.randomUUID();
        long t0 = 10_000_000L;

        mgr.markStrongActivity(player, 0, 0, t0);
        assertTrue(mgr.isPlayerActive(player, false, t0 + 60_000L));

        // Pure camera rotation (same block) at 110s must NOT extend activity past 120s
        assertFalse(mgr.handleMove(player, 0, 64, 0, 0, 64, 0, false, t0 + 110_000L));
        assertFalse(mgr.isPlayerActive(player, false, t0 + 121_000L));

        // Small back-and-forth macro (2 blocks) must NOT reset AFK
        for (int i = 0; i < 10; i++) {
            assertFalse(mgr.handleMove(player, 0, 64, 0, 1, 64, 0, false, t0 + 125_000L + i * 500L));
            assertFalse(mgr.handleMove(player, 1, 64, 0, 0, 64, 0, false, t0 + 125_250L + i * 500L));
        }
        assertFalse(mgr.isPlayerActive(player, false, t0 + 135_000L));

        // Water/vehicle movement must NOT reset AFK
        for (int x = 1; x <= 10; x++) {
            assertFalse(mgr.handleMove(player, x - 1, 64, 0, x, 64, 0, true, t0 + 140_000L + x * 500L));
        }
        assertFalse(mgr.isPlayerActive(player, false, t0 + 150_000L));

        // Genuine walking >= 6 unique blocks away DOES reset AFK
        boolean reset = false;
        for (int x = 1; x <= 8; x++) {
            if (mgr.handleMove(player, x - 1, 64, 0, x, 64, 0, false, t0 + 160_000L + x * 300L)) {
                reset = true;
            }
        }
        assertTrue(reset);
        assertTrue(mgr.isPlayerActive(player, false, t0 + 165_000L));

        // /afk immediately stops activity
        assertTrue(mgr.isAfkCommand("/afk"));
        mgr.markManualAfk(player, true, t0 + 166_000L);
        assertFalse(mgr.isPlayerActive(player, false, t0 + 166_000L));

        // External Afk plugin also stops activity
        mgr.markStrongActivity(player, 10, 10, t0 + 170_000L);
        assertFalse(mgr.isPlayerActive(player, true, t0 + 170_000L));
        assertTrue(mgr.isPlayerActive(player, false, t0 + 170_000L));
    }
}
