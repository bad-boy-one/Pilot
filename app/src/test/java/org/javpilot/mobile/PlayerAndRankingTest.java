package org.javpilot.mobile;

import static org.junit.Assert.*;
import org.json.*;
import org.junit.Test;

public class PlayerAndRankingTest {
  @Test public void swipeDistancesAndBoundaries() {
    assertEquals(70_000, SwipeSeekLayout.target(10_000, 300_000, 0.5f));
    assertEquals(0, SwipeSeekLayout.target(10_000, 300_000, -1f));
    assertEquals(30_000, SwipeSeekLayout.target(20_000, 30_000, 1f));
  }

  @Test public void studioRanksRetainOrderAndValidateIdentities() throws Exception {
    JSONArray rows = new JSONArray();
    for (String id : new String[]{"120326_001", "../invalid", "120326_001", "120326_002"})
      rows.put(new JSONObject().put("MovieID", id).put("Title", "Example"));
    JSONObject result = Catalog.studioList(Site.IPPONDO, new JSONObject().put("Rows", rows));
    assertFalse(result.getBoolean("more"));
    JSONArray items = result.getJSONArray("items");
    assertEquals(2, items.length());
    assertEquals("120326_002", items.getJSONObject(1).getString("code"));
    assertEquals("https://www.1pondo.tv/movies/120326_001/", items.getJSONObject(0).getString("url"));
    assertThrows(IllegalArgumentException.class, () -> Site.IPPONDO.listUrl("", 1, "daily"));
    assertEquals("https://javmenu.com/zh/rank/censored/month", Site.JAVMENU.listUrl("", 1, "monthly"));
  }
}
