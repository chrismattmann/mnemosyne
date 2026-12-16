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
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the files that <code>resource.properties</code> and
 * <code>workflow.properties</code> refer to.
 *
 * <p>
 * The settings are written <code>file://[RESMGR_HOME]/policy</code>, with the
 * variable replaced by whatever the environment holds. On Windows that gives
 * <code>file://C:\resmgr/policy</code>, which is not a URI.
 * </p>
 */
public final class ConfigFileUris {

    private static final Pattern WINDOWS_PATH = Pattern
            .compile("file:(?://)?([A-Za-z]:[\\\\/].*)");

    private ConfigFileUris() {
    }

    /**
     * A Windows path after <code>file:</code> or <code>file://</code> is used
     * as it stands, spaces and percent signs included. Anything else has to be
     * a <code>file</code> URI.
     */
    public static File toFile(String uri) throws URISyntaxException {
        Matcher windowsPath = WINDOWS_PATH.matcher(uri);
        if (windowsPath.matches()) {
            return new File(windowsPath.group(1));
        }
        return new File(new URI(uri));
    }
}
