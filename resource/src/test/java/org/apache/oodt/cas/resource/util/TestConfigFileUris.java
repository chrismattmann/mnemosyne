/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.oodt.cas.resource.util;

import java.io.File;
import java.net.URISyntaxException;

import junit.framework.TestCase;

/**
 * Compared as files, so that these hold whichever system runs them.
 */
public class TestConfigFileUris extends TestCase {

    public void testAWindowsHomeInAFileSetting() throws Exception {
        assertEquals(new File("C:\\resmgr/policy"),
                ConfigFileUris.toFile("file://C:\\resmgr/policy"));
        assertEquals(new File("C:/resmgr/policy"),
                ConfigFileUris.toFile("file://C:/resmgr/policy"));
        assertEquals(new File("C:\\resmgr\\policy"),
                ConfigFileUris.toFile("file:C:\\resmgr\\policy"));
    }

    public void testAWindowsPathIsNotDecoded() throws Exception {
        assertEquals(new File("C:\\Program Files\\100%20\\policy"),
                ConfigFileUris.toFile("file://C:\\Program Files\\100%20\\policy"));
    }

    public void testAFileUriIsReadAsOne() throws Exception {
        File dir = new File("a dir").getAbsoluteFile();
        assertEquals(dir, ConfigFileUris.toFile(dir.toURI().toString()));
        assertEquals(new File("/resmgr/policy"),
                ConfigFileUris.toFile("file:///resmgr/policy"));
    }

    public void testWhatIsNeitherIsStillRefused() {
        try {
            ConfigFileUris.toFile("file:///not a uri");
            fail("a malformed uri was accepted");
        } catch (URISyntaxException expected) {
            // as before
        }
    }
}
