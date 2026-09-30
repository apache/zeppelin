/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.zeppelin.interpreter.util;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

@DisabledOnOs(OS.WINDOWS)
class ProcessLauncherTest {

  @Test
  void watchdogKillsProcessThatStartsAfterForcibleDestroyIsRequested() throws Exception {
    ProcessLauncher.ProcessWatchdog watchdog = new ProcessLauncher.ProcessWatchdog();

    // DefaultExecutor starts the process on its own thread, so the kill can come first.
    watchdog.destroyProcessForcibly();
    Process process = new ProcessBuilder("sleep", "60").start();
    try {
      watchdog.start(process);

      assertTrue(process.waitFor(10, TimeUnit.SECONDS),
          "the process that started after the kill was requested is still running");
    } finally {
      process.destroyForcibly();
    }
  }
}
