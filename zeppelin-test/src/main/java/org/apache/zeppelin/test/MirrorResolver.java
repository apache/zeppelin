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

package org.apache.zeppelin.test;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Picks the Apache mirror that {@link DownloadUtils} downloads from.
 */
final class MirrorResolver {
  private static final Logger LOGGER = LoggerFactory.getLogger(MirrorResolver.class);

  static final String LOOKUP_URL = "https://www.apache.org/dyn/closer.lua?preferred=true";
  static final String DEFAULT_MIRROR_URL = "https://dlcdn.apache.org/";

  /** Returns the preferred mirror URL. */
  interface Lookup {
    String lookup() throws IOException;
  }

  private MirrorResolver() {
  }

  // A failed lookup must not fail DownloadUtils' class initialization, which the JVM never retries.
  static String resolve(Lookup lookup) {
    try {
      return lookup.lookup();
    } catch (IOException e) {
      LOGGER.warn("Unable to look up the Apache mirror from {}, using {}", LOOKUP_URL,
          DEFAULT_MIRROR_URL, e);
      return DEFAULT_MIRROR_URL;
    }
  }
}
