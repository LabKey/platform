/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.labkey.api.test;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.message.Message;
import org.apache.logging.log4j.simple.SimpleLogger;
import org.apache.logging.log4j.util.PropertiesUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Keeps a test's expected errors out of the server log, where the test harness would report them */
public class CapturingLogger extends SimpleLogger
{
    private record Entry(Level level, String message) {}

    private final List<Entry> _entries = new ArrayList<>();

    public CapturingLogger()
    {
        super("CapturingLogger", Level.INFO, false, false, false, false, "", null, new PropertiesUtil(new Properties()), null);
    }

    @Override
    public void logMessage(String fqcn, Level level, Marker marker, Message message, Throwable throwable)
    {
        _entries.add(new Entry(level, message.getFormattedMessage()));
    }

    /** The messages logged at this level or a more severe one */
    public List<String> getMessages(Level minimum)
    {
        return _entries.stream().filter(entry -> entry.level().isMoreSpecificThan(minimum)).map(Entry::message).toList();
    }
}
