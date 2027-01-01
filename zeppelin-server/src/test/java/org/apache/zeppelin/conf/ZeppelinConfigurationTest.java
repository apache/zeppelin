/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.zeppelin.conf;


import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.junit.jupiter.api.Test;

import java.net.MalformedURLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZeppelinConfigurationTest {

  @Test
  void personalAssistantKeysAreOptIn() {
    ZeppelinConfiguration config = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    assertFalse(config.usePersonalAssistantKeys());
    config.setProperty("zeppelin.assistant.personal.keys", "true");
    assertTrue(config.usePersonalAssistantKeys());
  }

  @Test
  void getAllowedOrigins2Test() throws MalformedURLException {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("test-zeppelin-site2.xml");
    List<String> origins = zConf.getAllowedOrigins();
    assertEquals(2, origins.size());
    assertEquals("http://onehost:8080", origins.get(0));
    assertEquals("http://otherhost.com", origins.get(1));
  }

  @Test
  void getAllowedOrigins1Test() throws MalformedURLException {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("test-zeppelin-site1.xml");
    List<String> origins = zConf.getAllowedOrigins();
    assertEquals(1, origins.size());
    assertEquals("http://onehost:8080", origins.get(0));
  }

  @Test
  void getAllowedOriginsNoneTest() throws MalformedURLException {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    List<String> origins = zConf.getAllowedOrigins();
    assertTrue(origins.isEmpty());
  }

  @Test
  void isWindowsPathTestTrue() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    Boolean isIt = zConf.isWindowsPath("c:\\test\\file.txt");
    assertTrue(isIt);
  }

  @Test
  void isWindowsPathTestFalse() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    Boolean isIt = zConf.isWindowsPath("~/test/file.xml");
    assertFalse(isIt);
  }

  @Test
  void isWindowsPathTestNull() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    Boolean isIt = zConf.isWindowsPath(null);
    assertFalse(isIt);
  }

  @Test
  void isPathWithSchemeTestTrue() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    Boolean isIt = zConf.isPathWithScheme("hdfs://hadoop.example.com/zeppelin/notebook");
    assertTrue(isIt);
  }

  @Test
  void isPathWithSchemeTestFalse() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    Boolean isIt = zConf.isPathWithScheme("~/test/file.xml");
    assertFalse(isIt);
  }

  @Test
  void isPathWithInvalidSchemeTest() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    Boolean isIt = zConf.isPathWithScheme("c:\\test\\file.txt");
    assertFalse(isIt);
  }

  @Test
  void getNotebookDirTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    String notebookLocation = zConf.getNotebookDir();
    assertTrue(notebookLocation.endsWith("notebook"));
  }

  @Test
  void isNotebookPublicTest() {

    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    boolean isIt = zConf.isNotebookPublic();
    assertTrue(isIt);
  }

  @Test
  void getPathTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    zConf.setProperty(ConfVars.ZEPPELIN_HOME.getVarName(), "/usr/lib/zeppelin");
    assertEquals("/usr/lib/zeppelin", zConf.getZeppelinHome());
    assertEquals("/usr/lib/zeppelin/conf", zConf.getConfDir());
  }

  @Test
  void getConfigFSPath() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    zConf.setProperty(ConfVars.ZEPPELIN_HOME.getVarName(), "/usr/lib/zeppelin");
    zConf.setProperty(ConfVars.ZEPPELIN_CONFIG_FS_DIR.getVarName(), "conf");
    assertEquals("/usr/lib/zeppelin/conf", zConf.getConfigFSDir(true));

    zConf.setProperty(ConfVars.ZEPPELIN_CONFIG_STORAGE_CLASS.getVarName(),
        "org.apache.zeppelin.storage.FileSystemConfigStorage");
    assertEquals("conf", zConf.getConfigFSDir(false));
  }

  @Test
  void checkParseException() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    // when
    zConf.setProperty(ConfVars.ZEPPELIN_PORT.getVarName(), "luke skywalker");
    // then
    assertEquals(8080, zConf.getServerPort());

    // when
    zConf.setProperty(ConfVars.ZEPPELIN_PORT.getVarName(), "12345");
    // then
    assertEquals(12345, zConf.getServerPort());
  }

  @Test
  void getWebsocketIdleTimeoutDefaultTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    assertEquals(300000L, zConf.getWebsocketIdleTimeout());
  }

  @Test
  void getWebsocketIdleTimeoutOverrideTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    zConf.setProperty(ConfVars.ZEPPELIN_WEBSOCKET_IDLE_TIMEOUT.getVarName(), "600000");
    assertEquals(600000L, zConf.getWebsocketIdleTimeout());
  }

  @Test
  void getWebsocketHeartbeatIntervalDefaultTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    assertEquals(60000L, zConf.getWebsocketHeartbeatInterval());
  }

  @Test
  void getWebsocketHeartbeatIntervalOverrideTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    zConf.setProperty(ConfVars.ZEPPELIN_WEBSOCKET_HEARTBEAT_INTERVAL.getVarName(), "30000");
    assertEquals(30000L, zConf.getWebsocketHeartbeatInterval());
  }

  @Test
  void getWebsocketHeartbeatIntervalDisabledTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    zConf.setProperty(ConfVars.ZEPPELIN_WEBSOCKET_HEARTBEAT_INTERVAL.getVarName(), "0");
    assertEquals(0L, zConf.getWebsocketHeartbeatInterval());
  }

  @Test
  void getWebsocketHeartbeatMaxMissedPongsDefaultTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    assertEquals(3, zConf.getWebsocketHeartbeatMaxMissedPongs());
  }

  @Test
  void getWebsocketHeartbeatMaxMissedPongsOverrideTest() {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load("zeppelin-test-site.xml");
    zConf.setProperty(ConfVars.ZEPPELIN_WEBSOCKET_HEARTBEAT_MAX_MISSED_PONGS.getVarName(), "5");
    assertEquals(5, zConf.getWebsocketHeartbeatMaxMissedPongs());
  }
}
