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
package org.labkey.api.mcp;

import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.labkey.api.action.ApiJsonForm;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class PromptForm implements ApiJsonForm
{
    private Object _rawAdditionalContext;
    private Map<String, Map<String, String>> _additionalContext = Map.of();

    /**
     * Values are String or Map<String, String>
     */
    public Map<String, Map<String, String>> getAdditionalContext()
    {
        return _additionalContext;
    }

    @Setter
    @Getter
    public String conversationId;

    @Getter
    @Setter
    public String prompt;

    public @Nullable String validateAdditionalContext()
    {
        if (_rawAdditionalContext == null || _rawAdditionalContext == JSONObject.NULL)
            return null;

        if (!(_rawAdditionalContext instanceof JSONObject context))
            return "\"additionalContext\" must be an object";

        Map<String, Map<String, String>> result = new LinkedHashMap<>();

        for (String key : context.keySet())
        {
            Object value = context.get(key);


            if (value == JSONObject.NULL)
            {
                // Null values are fine, the keys are used to lookup prompt resources, and the values are for hints
                result.put(key, null);
            }
            else if (value instanceof JSONObject nested)
            {
                Map<String, String> nestedMap = new LinkedHashMap<>();

                for (String nestedKey : nested.keySet())
                {
                    if (!(nested.get(nestedKey) instanceof String nv))
                        return String.format("additionalContext.%s.%s must be a string.", key, nestedKey);
                    nestedMap.put(nestedKey, nv);
                }

                result.put(key, nestedMap);
            }
            else
            {
                return String.format("additionalContext.%s must be null or an object of strings.", key);
            }
        }

        _additionalContext = Collections.unmodifiableMap(result);

        return null;
    }

    @Override
    public void bindJson(JSONObject json)
    {
        if (json.has("conversationId"))
            setConversationId(json.getString("conversationId"));

        if (json.has("prompt"))
            setPrompt(json.getString("prompt"));

        if (json.has("additionalContext"))
            _rawAdditionalContext = json.get("additionalContext");
    }
}
