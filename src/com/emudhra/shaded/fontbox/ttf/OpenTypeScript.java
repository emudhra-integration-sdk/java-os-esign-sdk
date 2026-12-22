/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.emudhra.shaded.fontbox.ttf;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.LineNumberReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.Map.Entry;
import java.util.StringTokenizer;
import java.util.TreeMap;

import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

/**
 * A class for mapping Unicode codepoints to OpenType script tags
 *
 * @author Aaron Madlon-Kay
 *
 * @see <a href="https://www.microsoft.com/typography/otspec/scripttags.htm">Microsoft Typography:
 * Script Tags</a>
 * @see <a href="https://www.unicode.org/reports/tr24/">Unicode Script Property</a>
 */
public final class OpenTypeScript
{
    private static final Logger LOG = LogManager.getLogger(OpenTypeScript.class);

    public static final String INHERITED = "Inherited";
    public static final String UNKNOWN = "Unknown";
    public static final String TAG_DEFAULT = "DFLT";

    @SafeVarargs
    private static Map<String, String[]> mapOf(Map.Entry<String, String[]>... entries)
    {
        Map<String, String[]> map = new java.util.HashMap<>(entries.length * 2);
        for (Map.Entry<String, String[]> e : entries)
        {
            map.put(e.getKey(), e.getValue());
        }
        return java.util.Collections.unmodifiableMap(map);
    }

    /**
     * A map associating Unicode scripts with one or more OpenType script tags. Script tags are not
     * necessarily the same as Unicode scripts. A single Unicode script may correspond to multiple
     * tags, especially when there has been a revision to the latter (e.g. Bengali -> [bng2, beng]).
     * When there are multiple tags, they are ordered from newest to oldest.
     *
     * @see <a href="https://www.microsoft.com/typography/otspec/scripttags.htm">Microsoft
     * Typography: Script Tags</a>
     */
    private static final Map<String, String[]> UNICODE_SCRIPT_TO_OPENTYPE_TAG_MAP = mapOf(
            new java.util.AbstractMap.SimpleImmutableEntry<>("Adlam", new String[] { "adlm" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Ahom", new String[] { "ahom" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Anatolian_Hieroglyphs", new String[] { "hluw" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Arabic", new String[] { "arab" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Armenian", new String[] { "armn" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Avestan", new String[] { "avst" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Balinese", new String[] { "bali" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Bamum", new String[] { "bamu" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Bassa_Vah", new String[] { "bass" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Batak", new String[] { "batk" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Bengali", new String[] { "bng2", "beng" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Bhaiksuki", new String[] { "bhks" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Bopomofo", new String[] { "bopo" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Brahmi", new String[] { "brah" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Braille", new String[] { "brai" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Buginese", new String[] { "bugi" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Buhid", new String[] { "buhd" }),
            // Byzantine Music: byzm
            new java.util.AbstractMap.SimpleImmutableEntry<>("Canadian_Aboriginal", new String[] { "cans" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Carian", new String[] { "cari" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Caucasian_Albanian", new String[] { "aghb" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Chakma", new String[] { "cakm" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Cham", new String[] { "cham" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Cherokee", new String[] { "cher" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Common", new String[] { TAG_DEFAULT }), // "Default" in OpenType
            new java.util.AbstractMap.SimpleImmutableEntry<>("Coptic", new String[] { "copt" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Cuneiform", new String[] { "xsux" }), // "Sumero-Akkadian Cuneiform" in OpenType
            new java.util.AbstractMap.SimpleImmutableEntry<>("Cypriot", new String[] { "cprt" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Cyrillic", new String[] { "cyrl" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Deseret", new String[] { "dsrt" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Devanagari", new String[] { "dev2", "deva" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Duployan", new String[] { "dupl" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Egyptian_Hieroglyphs", new String[] { "egyp" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Elbasan", new String[] { "elba" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Ethiopic", new String[] { "ethi" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Georgian", new String[] { "geor" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Glagolitic", new String[] { "glag" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Gothic", new String[] { "goth" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Grantha", new String[] { "gran" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Greek", new String[] { "grek" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Gujarati", new String[] { "gjr2", "gujr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Gurmukhi", new String[] { "gur2", "guru" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Han", new String[] { "hani" }), // "CJK Ideographic" in OpenType
            new java.util.AbstractMap.SimpleImmutableEntry<>("Hangul", new String[] { "hang" }),
            // Hangul Jamo: jamo
            new java.util.AbstractMap.SimpleImmutableEntry<>("Hanunoo", new String[] { "hano" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Hatran", new String[] { "hatr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Hebrew", new String[] { "hebr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Hiragana", new String[] { "kana" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Imperial_Aramaic", new String[] { "armi" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>(INHERITED, new String[] { INHERITED }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Inscriptional_Pahlavi", new String[] { "phli" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Inscriptional_Parthian", new String[] { "prti" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Javanese", new String[] { "java" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Kaithi", new String[] { "kthi" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Kannada", new String[] { "knd2", "knda" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Katakana", new String[] { "kana" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Kayah_Li", new String[] { "kali" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Kharoshthi", new String[] { "khar" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Khmer", new String[] { "khmr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Khojki", new String[] { "khoj" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Khudawadi", new String[] { "sind" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Lao", new String[] { "lao " }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Latin", new String[] { "latn" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Lepcha", new String[] { "lepc" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Limbu", new String[] { "limb" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Linear_A", new String[] { "lina" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Linear_B", new String[] { "linb" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Lisu", new String[] { "lisu" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Lycian", new String[] { "lyci" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Lydian", new String[] { "lydi" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Mahajani", new String[] { "mahj" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Malayalam", new String[] { "mlm2", "mlym" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Mandaic", new String[] { "mand" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Manichaean", new String[] { "mani" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Marchen", new String[] { "marc" }),
            // Mathematical Alphanumeric Symbols: math
            new java.util.AbstractMap.SimpleImmutableEntry<>("Meetei_Mayek", new String[] { "mtei" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Mende_Kikakui", new String[] { "mend" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Meroitic_Cursive", new String[] { "merc" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Meroitic_Hieroglyphs", new String[] { "mero" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Miao", new String[] { "plrd" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Modi", new String[] { "modi" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Mongolian", new String[] { "mong" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Mro", new String[] { "mroo" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Multani", new String[] { "mult" }),
            // Musical Symbols: musc
            new java.util.AbstractMap.SimpleImmutableEntry<>("Myanmar", new String[] { "mym2", "mymr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Nabataean", new String[] { "nbat" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Newa", new String[] { "newa" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("New_Tai_Lue", new String[] { "talu" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Nko", new String[] { "nko " }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Ogham", new String[] { "ogam" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Ol_Chiki", new String[] { "olck" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_Italic", new String[] { "ital" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_Hungarian", new String[] { "hung" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_North_Arabian", new String[] { "narb" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_Permic", new String[] { "perm" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_Persian", new String[] { "xpeo" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_South_Arabian", new String[] { "sarb" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Old_Turkic", new String[] { "orkh" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Oriya", new String[] { "ory2", "orya" }), // "Odia (formerly Oriya)" in OpenType
            new java.util.AbstractMap.SimpleImmutableEntry<>("Osage", new String[] { "osge" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Osmanya", new String[] { "osma" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Pahawh_Hmong", new String[] { "hmng" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Palmyrene", new String[] { "palm" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Pau_Cin_Hau", new String[] { "pauc" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Phags_Pa", new String[] { "phag" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Phoenician", new String[] { "phnx" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Psalter_Pahlavi", new String[] { "phlp" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Rejang", new String[] { "rjng" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Runic", new String[] { "runr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Samaritan", new String[] { "samr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Saurashtra", new String[] { "saur" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Sharada", new String[] { "shrd" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Shavian", new String[] { "shaw" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Siddham", new String[] { "sidd" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("SignWriting", new String[] { "sgnw" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Sinhala", new String[] { "sinh" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Sora_Sompeng", new String[] { "sora" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Sundanese", new String[] { "sund" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Syloti_Nagri", new String[] { "sylo" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Syriac", new String[] { "syrc" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tagalog", new String[] { "tglg" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tagbanwa", new String[] { "tagb" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tai_Le", new String[] { "tale" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tai_Tham", new String[] { "lana" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tai_Viet", new String[] { "tavt" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Takri", new String[] { "takr" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tamil", new String[] { "tml2", "taml" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tangut", new String[] { "tang" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Telugu", new String[] { "tel2", "telu" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Thaana", new String[] { "thaa" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Thai", new String[] { "thai" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tibetan", new String[] { "tibt" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tifinagh", new String[] { "tfng" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Tirhuta", new String[] { "tirh" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Ugaritic", new String[] { "ugar" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>(UNKNOWN, new String[] { TAG_DEFAULT }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Vai", new String[] { "vai " }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Warang_Citi", new String[] { "wara" }),
            new java.util.AbstractMap.SimpleImmutableEntry<>("Yi", new String[] { "yi  " })
    );

    private static int[] unicodeRangeStarts;
    private static String[] unicodeRangeScripts;

    static
    {
        String path = "/com/emudhra/shaded/fontbox/unicode/Scripts.txt";
        try (InputStream resourceAsStream = OpenTypeScript.class.getResourceAsStream(path);
             InputStream input = new BufferedInputStream(resourceAsStream))
        {
            parseScriptsFile(input);
        }
        catch (IOException e)
        {
            LOG.warn(() -> "Could not parse Scripts.txt, mirroring char map will be empty: " + 
                    e.getMessage(), e);
        }
    }

    private OpenTypeScript()
    {
    }

    private static void parseScriptsFile(InputStream inputStream) throws IOException
    {
        Map<int[], String> unicodeRanges = new TreeMap<>(Comparator.comparingInt(o -> o[0]));
        try (LineNumberReader rd = new LineNumberReader(new InputStreamReader(inputStream, StandardCharsets.US_ASCII)))
        {
            int[] lastRange = { Integer.MIN_VALUE, Integer.MIN_VALUE };
            String lastScript = null;
            do
            {
                String s = rd.readLine();
                if (s == null)
                {
                    break;
                }
                
                // ignore comments
                int comment = s.indexOf('#');
                if (comment != -1)
                {
                    s = s.substring(0, comment);
                }
                
                if (s.length() < 2)
                {
                    continue;
                }
                
                StringTokenizer st = new StringTokenizer(s, ";");
                int nFields = st.countTokens();
                if (nFields < 2)
                {
                    continue;
                }
                String characters = st.nextToken().trim();
                String script = st.nextToken().trim();
                int[] range = new int[2];
                int rangeDelim = characters.indexOf("..");
                if (rangeDelim == -1)
                {
                    range[0] = range[1] = Integer.parseInt(characters, 16);
                }
                else
                {
                    range[0] = Integer.parseInt(characters.substring(0, rangeDelim), 16);
                    range[1] = Integer.parseInt(characters.substring(rangeDelim + 2), 16);
                }
                if (range[0] == lastRange[1] + 1 && script.equals(lastScript))
                {
                    // Combine with previous range
                    lastRange[1] = range[1];
                }
                else
                {
                    unicodeRanges.put(range, script);
                    lastRange = range;
                    lastScript = script;
                }
            }
            while (true);
        }

        unicodeRangeStarts = new int[unicodeRanges.size()];
        unicodeRangeScripts = new String[unicodeRanges.size()];
        int i = 0;
        for (Entry<int[], String> e : unicodeRanges.entrySet())
        {
            unicodeRangeStarts[i] = e.getKey()[0];
            unicodeRangeScripts[i] = e.getValue();
            i++;
        }
    }

    /**
     * Obtain the Unicode script associated with the given Unicode codepoint.
     *
     * @param codePoint
     * @return A Unicode script string, or {@code #UNKNOWN} if unknown
     */
    private static String getUnicodeScript(int codePoint)
    {
        ensureValidCodePoint(codePoint);
        int type = Character.getType(codePoint);
        if (type == Character.UNASSIGNED)
        {
            return UNKNOWN;
        }
        int scriptIndex = Arrays.binarySearch(unicodeRangeStarts, codePoint);
        if (scriptIndex < 0)
        {
            scriptIndex = -scriptIndex - 2;
        }
        return unicodeRangeScripts[scriptIndex];
    }

    /**
     * Obtain the OpenType script tags associated with the given Unicode codepoint.
     *
     * The result may contain the special value {@code #INHERITED}, which indicates that the codepoint's script can only
     * be determined by its context.
     *
     * Unknown codepoints are mapped to {@code #TAG_DEFAULT}.
     *
     * @param codePoint the unicode codepoint of the OpenType script tag
     * @return An array of four-char script tags
     */
    public static String[] getScriptTags(int codePoint)
    {
        ensureValidCodePoint(codePoint);
        String unicode = getUnicodeScript(codePoint);
        return UNICODE_SCRIPT_TO_OPENTYPE_TAG_MAP.get(unicode);
    }

    private static void ensureValidCodePoint(int codePoint)
    {
        if (codePoint < Character.MIN_CODE_POINT || codePoint > Character.MAX_CODE_POINT)
        {
            throw new IllegalArgumentException("Invalid codepoint: " + codePoint);
        }
    }
}
