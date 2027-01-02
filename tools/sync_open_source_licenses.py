"""Synchronize and validate app/src/main/assets/open_source_licenses.json.

Usage:
    python -B tools/sync_open_source_licenses.py          # Validate catalog, root GPL-3.0 license & compatibility whitelist
    python -B tools/sync_open_source_licenses.py --check  # Same as default (read-only static check)
    python -B tools/sync_open_source_licenses.py --sync   # Resolve real Gradle runtime artifacts and rewrite JSON
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import tomllib
from typing import Sequence
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
CATALOG_PATH = ROOT / "app/src/main/assets/open_source_licenses.json"
ROOT_LICENSE_PATH = ROOT / "LICENSE"
PROTOCOLS_DOC = ROOT / "docs/USB_IR_PROTOCOLS.md"

PROJECT_LICENSE_ID = "project:FreeDivers/Rimoat"
PROJECT_SPDX_LICENSE = "GPL-3.0-or-later"
ROOT_GPL_3_0_FILE_SHA256 = '3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986'

APACHE_2_0_URL = "http://www.apache.org/licenses/LICENSE-2.0.txt"
APACHE_2_0_HTTPS_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt"
BSD_2_URL = "https://opensource.org/licenses/BSD-2-Clause"
BSD_3_URL = "https://opensource.org/licenses/BSD-3-Clause"
MIT_URL = "https://opensource.org/licenses/MIT"
ISC_URL = "https://opensource.org/licenses/ISC"
ZERO_BSD_URL = "https://opensource.org/licenses/0BSD"
UNLICENSE_URL = "https://unlicense.org/UNLICENSE"
EPL_2_0_URL = "https://www.eclipse.org/org/documents/epl-2.0/EPL-2.0.txt"
USB_SERIAL_MIT_URL = "https://raw.githubusercontent.com/mik3y/usb-serial-for-android/v3.9.0/LICENSE.txt"
YS_IRTM_MIT_URL = "https://raw.githubusercontent.com/mcauser/micropython-ys-irtm/master/LICENSE.txt"
SMARTIR_MIT_URL = "https://raw.githubusercontent.com/smartHomeHub/SmartIR/3dca407e3c475b57c02c08b97ae521a4ef0bbf43/LICENSE"
SMARTIR_LITINOVEWEEDLE_MIT_URL = "https://raw.githubusercontent.com/litinoveweedle/SmartIR/cbccf9c368c87dc53010193d5b748d25c34c3e09/LICENSE"
CC_BY_3_0_URL = "https://creativecommons.org/licenses/by/3.0/legalcode.txt"
CC_BY_4_0_URL = "https://creativecommons.org/licenses/by/4.0/legalcode.txt"
CC_BY_SA_3_0_URL = "https://creativecommons.org/licenses/by-sa/3.0/legalcode.txt"
CC_BY_SA_4_0_URL = "https://creativecommons.org/licenses/by-sa/4.0/legalcode.txt"
CC0_1_0_URL = "https://creativecommons.org/publicdomain/zero/1.0/legalcode.txt"
GPL_2_0_URL = "https://www.gnu.org/licenses/old-licenses/gpl-2.0.txt"
GPL_3_0_URL = "https://www.gnu.org/licenses/gpl-3.0.txt"
LGPL_2_1_URL = "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt"
LGPL_3_0_URL = "https://www.gnu.org/licenses/lgpl-3.0.txt"

# Licenses bidirectionally compatible with Rimoat's GPL-3.0-or-later license and packaged Apache-2.0 AndroidX runtime.
COMPATIBLE_CODE_LICENSES: frozenset[str] = frozenset({
    "CC0-1.0",
    "Public Domain",
    "Unlicense",
    "0BSD",
    "MIT",
    "BSD-2-Clause",
    "BSD-3-Clause",
    "ISC",
    "Apache-2.0",
    "EPL-2.0",
    "LGPL-2.1-only",
    "LGPL-2.1-or-later",
    "LGPL-3.0",
    "LGPL-3.0-only",
    "LGPL-3.0-or-later",
    "GPL-2.0-or-later",
    "GPL-3.0",
    "GPL-3.0-only",
    "GPL-3.0-or-later",
})

# Documentation and external protocol specification reference licenses (not for linked Maven code dependencies).
COMPATIBLE_DOC_REFERENCE_LICENSES: frozenset[str] = frozenset({
    "CC-BY-3.0",
    "CC-BY-4.0",
    "CC-BY-SA-3.0",
    "CC-BY-SA-4.0",
})

COMPATIBLE_LICENSE_WHITELIST: frozenset[str] = (
    COMPATIBLE_CODE_LICENSES | COMPATIBLE_DOC_REFERENCE_LICENSES
)

FORBIDDEN_GPL2_ONLY_IDENTIFIERS: frozenset[str] = frozenset({
    "gpl-2.0-only",
    "gpl-2.0",
    "gplv2",
    "gplv2-only",
    "gpl-2",
    "gpl 2.0",
    "gpl 2.0 only",
    "gnu general public license v2.0 only",
})

FORBIDDEN_UPSTREAM_TOKENS: tuple[str, ...] = (
    "probonopd/irdb",
    "probonopd",
)

FORBIDDEN_OBLIGATION_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("probonopd_irdb_source", re.compile(r"(?i)probonopd/irdb")),
    ("free_sample_obligation", re.compile(r"(?i)\bfree\s+(?:hardware\s+)?samples?\b")),
    ("hardware_sample_obligation", re.compile(r"(?i)\bhardware\s+samples?\b")),
    ("send_sample_obligation", re.compile(r"(?i)\bsend\s+(?:a|one|us|the\s+author)\s+(?:free\s+)?sample\b")),
    ("mandatory_reporting_obligation", re.compile(r"(?i)\bmandatory\s+(?:registration|reporting|notification)\b")),
    ("notify_author_obligation", re.compile(r"(?i)\bmust\s+notify\s+the\s+(?:author|copyright\s+holder|licensor)\b")),
    ("gpl_2_0_only_restriction", re.compile(r"(?i)\b(?:gpl-2\.0-only|version\s+2\s+only\s+of\s+the\s+license)\b")),
)

LGPL_2_1_ONLY_SECTION3_GPL3_RE = re.compile(
    r"(?is)(?:\bsection\s+3\b.{0,240}\bgpl(?:[- ]?3(?:\.0)?|v3)\b|\bgpl(?:[- ]?3(?:\.0)?|v3)\b.{0,240}\bsection\s+3\b)"
)

APACHE_2_0_TEXT = 'Apache License\n                           Version 2.0, January 2004\n                        http://www.apache.org/licenses/\n\n   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION\n\n   1. Definitions.\n\n      "License" shall mean the terms and conditions for use, reproduction,\n      and distribution as defined by Sections 1 through 9 of this document.\n\n      "Licensor" shall mean the copyright owner or entity authorized by\n      the copyright owner that is granting the License.\n\n      "Legal Entity" shall mean the union of the acting entity and all\n      other entities that control, are controlled by, or are under common\n      control with that entity. For the purposes of this definition,\n      "control" means (i) the power, direct or indirect, to cause the\n      direction or management of such entity, whether by contract or\n      otherwise, or (ii) ownership of fifty percent (50%) or more of the\n      outstanding shares, or (iii) beneficial ownership of such entity.\n\n      "You" (or "Your") shall mean an individual or Legal Entity\n      exercising permissions granted by this License.\n\n      "Source" form shall mean the preferred form for making modifications,\n      including but not limited to software source code, documentation\n      source, and configuration files.\n\n      "Object" form shall mean any form resulting from mechanical\n      transformation or translation of a Source form, including but\n      not limited to compiled object code, generated documentation,\n      and conversions to other media types.\n\n      "Work" shall mean the work of authorship, whether in Source or\n      Object form, made available under the License, as indicated by a\n      copyright notice that is included in or attached to the work\n      (an example is provided in the Appendix below).\n\n      "Derivative Works" shall mean any work, whether in Source or Object\n      form, that is based on (or derived from) the Work and for which the\n      editorial revisions, annotations, elaborations, or other modifications\n      represent, as a whole, an original work of authorship. For the purposes\n      of this License, Derivative Works shall not include works that remain\n      separable from, or merely link (or bind by name) to the interfaces of,\n      the Work and Derivative Works thereof.\n\n      "Contribution" shall mean any work of authorship, including\n      the original version of the Work and any modifications or additions\n      to that Work or Derivative Works thereof, that is intentionally\n      submitted to Licensor for inclusion in the Work by the copyright owner\n      or by an individual or Legal Entity authorized to submit on behalf of\n      the copyright owner. For the purposes of this definition, "submitted"\n      means any form of electronic, verbal, or written communication sent\n      to the Licensor or its representatives, including but not limited to\n      communication on electronic mailing lists, source code control systems,\n      and issue tracking systems that are managed by, or on behalf of, the\n      Licensor for the purpose of discussing and improving the Work, but\n      excluding communication that is conspicuously marked or otherwise\n      designated in writing by the copyright owner as "Not a Contribution."\n\n      "Contributor" shall mean Licensor and any individual or Legal Entity\n      on behalf of whom a Contribution has been received by Licensor and\n      subsequently incorporated within the Work.\n\n   2. Grant of Copyright License. Subject to the terms and conditions of\n      this License, each Contributor hereby grants to You a perpetual,\n      worldwide, non-exclusive, no-charge, royalty-free, irrevocable\n      copyright license to reproduce, prepare Derivative Works of,\n      publicly display, publicly perform, sublicense, and distribute the\n      Work and such Derivative Works in Source or Object form.\n\n   3. Grant of Patent License. Subject to the terms and conditions of\n      this License, each Contributor hereby grants to You a perpetual,\n      worldwide, non-exclusive, no-charge, royalty-free, irrevocable\n      (except as stated in this section) patent license to make, have made,\n      use, offer to sell, sell, import, and otherwise transfer the Work,\n      where such license applies only to those patent claims licensable\n      by such Contributor that are necessarily infringed by their\n      Contribution(s) alone or by combination of their Contribution(s)\n      with the Work to which such Contribution(s) was submitted. If You\n      institute patent litigation against any entity (including a\n      cross-claim or counterclaim in a lawsuit) alleging that the Work\n      or a Contribution incorporated within the Work constitutes direct\n      or contributory patent infringement, then any patent licenses\n      granted to You under this License for that Work shall terminate\n      as of the date such litigation is filed.\n\n   4. Redistribution. You may reproduce and distribute copies of the\n      Work or Derivative Works thereof in any medium, with or without\n      modifications, and in Source or Object form, provided that You\n      meet the following conditions:\n\n      (a) You must give any other recipients of the Work or\n          Derivative Works a copy of this License; and\n\n      (b) You must cause any modified files to carry prominent notices\n          stating that You changed the files; and\n\n      (c) You must retain, in the Source form of any Derivative Works\n          that You distribute, all copyright, patent, trademark, and\n          attribution notices from the Source form of the Work,\n          excluding those notices that do not pertain to any part of\n          the Derivative Works; and\n\n      (d) If the Work includes a "NOTICE" text file as part of its\n          distribution, then any Derivative Works that You distribute must\n          include a readable copy of the attribution notices contained\n          within such NOTICE file, excluding those notices that do not\n          pertain to any part of the Derivative Works, in at least one\n          of the following places: within a NOTICE text file distributed\n          as part of the Derivative Works; within the Source form or\n          documentation, if provided along with the Derivative Works; or,\n          within a display generated by the Derivative Works, if and\n          wherever such third-party notices normally appear. The contents\n          of the NOTICE file are for informational purposes only and\n          do not modify the License. You may add Your own attribution\n          notices within Derivative Works that You distribute, alongside\n          or as an addendum to the NOTICE text from the Work, provided\n          that such additional attribution notices cannot be construed\n          as modifying the License.\n\n      You may add Your own copyright statement to Your modifications and\n      may provide additional or different license terms and conditions\n      for use, reproduction, or distribution of Your modifications, or\n      for any such Derivative Works as a whole, provided Your use,\n      reproduction, and distribution of the Work otherwise complies with\n      the conditions stated in this License.\n\n   5. Submission of Contributions. Unless You explicitly state otherwise,\n      any Contribution intentionally submitted for inclusion in the Work\n      by You to the Licensor shall be under the terms and conditions of\n      this License, without any additional terms or conditions.\n      Notwithstanding the above, nothing herein shall supersede or modify\n      the terms of any separate license agreement you may have executed\n      with Licensor regarding such Contributions.\n\n   6. Trademarks. This License does not grant permission to use the trade\n      names, trademarks, service marks, or product names of the Licensor,\n      except as required for reasonable and customary use in describing the\n      origin of the Work and reproducing the content of the NOTICE file.\n\n   7. Disclaimer of Warranty. Unless required by applicable law or\n      agreed to in writing, Licensor provides the Work (and each\n      Contributor provides its Contributions) on an "AS IS" BASIS,\n      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or\n      implied, including, without limitation, any warranties or conditions\n      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A\n      PARTICULAR PURPOSE. You are solely responsible for determining the\n      appropriateness of using or redistributing the Work and assume any\n      risks associated with Your exercise of permissions under this License.\n\n   8. Limitation of Liability. In no event and under no legal theory,\n      whether in tort (including negligence), contract, or otherwise,\n      unless required by applicable law (such as deliberate and grossly\n      negligent acts) or agreed to in writing, shall any Contributor be\n      liable to You for damages, including any direct, indirect, special,\n      incidental, or consequential damages of any character arising as a\n      result of this License or out of the use or inability to use the\n      Work (including but not limited to damages for loss of goodwill,\n      work stoppage, computer failure or malfunction, or any and all\n      other commercial damages or losses), even if such Contributor\n      has been advised of the possibility of such damages.\n\n   9. Accepting Warranty or Additional Liability. While redistributing\n      the Work or Derivative Works thereof, You may choose to offer,\n      and charge a fee for, acceptance of support, warranty, indemnity,\n      or other liability obligations and/or rights consistent with this\n      License. However, in accepting such obligations, You may act only\n      on Your own behalf and on Your sole responsibility, not on behalf\n      of any other Contributor, and only if You agree to indemnify,\n      defend, and hold each Contributor harmless for any liability\n      incurred by, or claims asserted against, such Contributor by reason\n      of your accepting any such warranty or additional liability.\n\n   END OF TERMS AND CONDITIONS\n\n   APPENDIX: How to apply the Apache License to your work.\n\n      To apply the Apache License to your work, attach the following\n      boilerplate notice, with the fields enclosed by brackets "[]"\n      replaced with your own identifying information. (Don\'t include\n      the brackets!)  The text should be enclosed in the appropriate\n      comment syntax for the file format. We also recommend that a\n      file or class name and description of purpose be included on the\n      same "printed page" as the copyright notice for easier\n      identification within third-party archives.\n\n   Copyright [yyyy] [name of copyright owner]\n\n   Licensed under the Apache License, Version 2.0 (the "License");\n   you may not use this file except in compliance with the License.\n   You may obtain a copy of the License at\n\n       http://www.apache.org/licenses/LICENSE-2.0\n\n   Unless required by applicable law or agreed to in writing, software\n   distributed under the License is distributed on an "AS IS" BASIS,\n   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.\n   See the License for the specific language governing permissions and\n   limitations under the License.'

BSD_3_PROTOBUF_TEXT = 'Copyright 2008 Google Inc.  All rights reserved.\n\nRedistribution and use in source and binary forms, with or without\nmodification, are permitted provided that the following conditions are\nmet:\n\n    * Redistributions of source code must retain the above copyright\nnotice, this list of conditions and the following disclaimer.\n    * Redistributions in binary form must reproduce the above\ncopyright notice, this list of conditions and the following disclaimer\nin the documentation and/or other materials provided with the\ndistribution.\n    * Neither the name of Google Inc. nor the names of its\ncontributors may be used to endorse or promote products derived from\nthis software without specific prior written permission.\n\nTHIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS\n"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT\nLIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR\nA PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT\nOWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,\nSPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT\nLIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,\nDATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY\nTHEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT\n(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE\nOF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.\n\nCode generated by the Protocol Buffer compiler is owned by the owner\nof the input file used when generating it.  This code is not\nstandalone and requires a support library to be linked with it.  This\nsupport library is itself covered by the above license.'

MIT_USB_SERIAL_TEXT = 'MIT License\n\nCopyright (c) 2011-2013 Google Inc.\nCopyright (c) 2013 Mike Wakerly\n\nPermission is hereby granted, free of charge, to any person obtaining a copy\nof this software and associated documentation files (the "Software"), to deal\nin the Software without restriction, including without limitation the rights\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\ncopies of the Software, and to permit persons to whom the Software is\nfurnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all\ncopies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\nSOFTWARE.'

MIT_YS_IRTM_TEXT = 'MIT License\n\nCopyright (c) 2019 Mike Causer\n\nPermission is hereby granted, free of charge, to any person obtaining a copy\nof this software and associated documentation files (the "Software"), to deal\nin the Software without restriction, including without limitation the rights\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\ncopies of the Software, and to permit persons to whom the Software is\nfurnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all\ncopies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\nSOFTWARE.'

MIT_SMARTIR_TEXT = 'MIT License\n\nCopyright (c) 2019 Vassilis Panos\n\nPermission is hereby granted, free of charge, to any person obtaining a copy\nof this software and associated documentation files (the "Software"), to deal\nin the Software without restriction, including without limitation the rights\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\ncopies of the Software, and to permit persons to whom the Software is\nfurnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all\ncopies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\nSOFTWARE.'

MIT_SMARTIR_LITINOVEWEEDLE_TEXT = 'MIT License\n\nCopyright (c) 2019 Vassilis Panos, 2024 Li Tin O\'ve Weedle\n\nPermission is hereby granted, free of charge, to any person obtaining a copy\nof this software and associated documentation files (the "Software"), to deal\nin the Software without restriction, including without limitation the rights\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\ncopies of the Software, and to permit persons to whom the Software is\nfurnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all\ncopies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\nSOFTWARE.'

CC_BY_SA_3_0_TEXT = 'Creative Commons Legal Code\n\nAttribution-ShareAlike 3.0 Unported\n\n    CREATIVE COMMONS CORPORATION IS NOT A LAW FIRM AND DOES NOT PROVIDE\n    LEGAL SERVICES. DISTRIBUTION OF THIS LICENSE DOES NOT CREATE AN\n    ATTORNEY-CLIENT RELATIONSHIP. CREATIVE COMMONS PROVIDES THIS\n    INFORMATION ON AN "AS-IS" BASIS. CREATIVE COMMONS MAKES NO WARRANTIES\n    REGARDING THE INFORMATION PROVIDED, AND DISCLAIMS LIABILITY FOR\n    DAMAGES RESULTING FROM ITS USE.\n\nLicense\n\nTHE WORK (AS DEFINED BELOW) IS PROVIDED UNDER THE TERMS OF THIS CREATIVE\nCOMMONS PUBLIC LICENSE ("CCPL" OR "LICENSE"). THE WORK IS PROTECTED BY\nCOPYRIGHT AND/OR OTHER APPLICABLE LAW. ANY USE OF THE WORK OTHER THAN AS\nAUTHORIZED UNDER THIS LICENSE OR COPYRIGHT LAW IS PROHIBITED.\n\nBY EXERCISING ANY RIGHTS TO THE WORK PROVIDED HERE, YOU ACCEPT AND AGREE\nTO BE BOUND BY THE TERMS OF THIS LICENSE. TO THE EXTENT THIS LICENSE MAY\nBE CONSIDERED TO BE A CONTRACT, THE LICENSOR GRANTS YOU THE RIGHTS\nCONTAINED HERE IN CONSIDERATION OF YOUR ACCEPTANCE OF SUCH TERMS AND\nCONDITIONS.\n\n1. Definitions\n\n a. "Adaptation" means a work based upon the Work, or upon the Work and\n    other pre-existing works, such as a translation, adaptation,\n    derivative work, arrangement of music or other alterations of a\n    literary or artistic work, or phonogram or performance and includes\n    cinematographic adaptations or any other form in which the Work may be\n    recast, transformed, or adapted including in any form recognizably\n    derived from the original, except that a work that constitutes a\n    Collection will not be considered an Adaptation for the purpose of\n    this License. For the avoidance of doubt, where the Work is a musical\n    work, performance or phonogram, the synchronization of the Work in\n    timed-relation with a moving image ("synching") will be considered an\n    Adaptation for the purpose of this License.\n b. "Collection" means a collection of literary or artistic works, such as\n    encyclopedias and anthologies, or performances, phonograms or\n    broadcasts, or other works or subject matter other than works listed\n    in Section 1(f) below, which, by reason of the selection and\n    arrangement of their contents, constitute intellectual creations, in\n    which the Work is included in its entirety in unmodified form along\n    with one or more other contributions, each constituting separate and\n    independent works in themselves, which together are assembled into a\n    collective whole. A work that constitutes a Collection will not be\n    considered an Adaptation (as defined below) for the purposes of this\n    License.\n c. "Creative Commons Compatible License" means a license that is listed\n    at https://creativecommons.org/compatiblelicenses that has been\n    approved by Creative Commons as being essentially equivalent to this\n    License, including, at a minimum, because that license: (i) contains\n    terms that have the same purpose, meaning and effect as the License\n    Elements of this License; and, (ii) explicitly permits the relicensing\n    of adaptations of works made available under that license under this\n    License or a Creative Commons jurisdiction license with the same\n    License Elements as this License.\n d. "Distribute" means to make available to the public the original and\n    copies of the Work or Adaptation, as appropriate, through sale or\n    other transfer of ownership.\n e. "License Elements" means the following high-level license attributes\n    as selected by Licensor and indicated in the title of this License:\n    Attribution, ShareAlike.\n f. "Licensor" means the individual, individuals, entity or entities that\n    offer(s) the Work under the terms of this License.\n g. "Original Author" means, in the case of a literary or artistic work,\n    the individual, individuals, entity or entities who created the Work\n    or if no individual or entity can be identified, the publisher; and in\n    addition (i) in the case of a performance the actors, singers,\n    musicians, dancers, and other persons who act, sing, deliver, declaim,\n    play in, interpret or otherwise perform literary or artistic works or\n    expressions of folklore; (ii) in the case of a phonogram the producer\n    being the person or legal entity who first fixes the sounds of a\n    performance or other sounds; and, (iii) in the case of broadcasts, the\n    organization that transmits the broadcast.\n h. "Work" means the literary and/or artistic work offered under the terms\n    of this License including without limitation any production in the\n    literary, scientific and artistic domain, whatever may be the mode or\n    form of its expression including digital form, such as a book,\n    pamphlet and other writing; a lecture, address, sermon or other work\n    of the same nature; a dramatic or dramatico-musical work; a\n    choreographic work or entertainment in dumb show; a musical\n    composition with or without words; a cinematographic work to which are\n    assimilated works expressed by a process analogous to cinematography;\n    a work of drawing, painting, architecture, sculpture, engraving or\n    lithography; a photographic work to which are assimilated works\n    expressed by a process analogous to photography; a work of applied\n    art; an illustration, map, plan, sketch or three-dimensional work\n    relative to geography, topography, architecture or science; a\n    performance; a broadcast; a phonogram; a compilation of data to the\n    extent it is protected as a copyrightable work; or a work performed by\n    a variety or circus performer to the extent it is not otherwise\n    considered a literary or artistic work.\n i. "You" means an individual or entity exercising rights under this\n    License who has not previously violated the terms of this License with\n    respect to the Work, or who has received express permission from the\n    Licensor to exercise rights under this License despite a previous\n    violation.\n j. "Publicly Perform" means to perform public recitations of the Work and\n    to communicate to the public those public recitations, by any means or\n    process, including by wire or wireless means or public digital\n    performances; to make available to the public Works in such a way that\n    members of the public may access these Works from a place and at a\n    place individually chosen by them; to perform the Work to the public\n    by any means or process and the communication to the public of the\n    performances of the Work, including by public digital performance; to\n    broadcast and rebroadcast the Work by any means including signs,\n    sounds or images.\n k. "Reproduce" means to make copies of the Work by any means including\n    without limitation by sound or visual recordings and the right of\n    fixation and reproducing fixations of the Work, including storage of a\n    protected performance or phonogram in digital form or other electronic\n    medium.\n\n2. Fair Dealing Rights. Nothing in this License is intended to reduce,\nlimit, or restrict any uses free from copyright or rights arising from\nlimitations or exceptions that are provided for in connection with the\ncopyright protection under copyright law or other applicable laws.\n\n3. License Grant. Subject to the terms and conditions of this License,\nLicensor hereby grants You a worldwide, royalty-free, non-exclusive,\nperpetual (for the duration of the applicable copyright) license to\nexercise the rights in the Work as stated below:\n\n a. to Reproduce the Work, to incorporate the Work into one or more\n    Collections, and to Reproduce the Work as incorporated in the\n    Collections;\n b. to create and Reproduce Adaptations provided that any such Adaptation,\n    including any translation in any medium, takes reasonable steps to\n    clearly label, demarcate or otherwise identify that changes were made\n    to the original Work. For example, a translation could be marked "The\n    original work was translated from English to Spanish," or a\n    modification could indicate "The original work has been modified.";\n c. to Distribute and Publicly Perform the Work including as incorporated\n    in Collections; and,\n d. to Distribute and Publicly Perform Adaptations.\n e. For the avoidance of doubt:\n\n     i. Non-waivable Compulsory License Schemes. In those jurisdictions in\n        which the right to collect royalties through any statutory or\n        compulsory licensing scheme cannot be waived, the Licensor\n        reserves the exclusive right to collect such royalties for any\n        exercise by You of the rights granted under this License;\n    ii. Waivable Compulsory License Schemes. In those jurisdictions in\n        which the right to collect royalties through any statutory or\n        compulsory licensing scheme can be waived, the Licensor waives the\n        exclusive right to collect such royalties for any exercise by You\n        of the rights granted under this License; and,\n   iii. Voluntary License Schemes. The Licensor waives the right to\n        collect royalties, whether individually or, in the event that the\n        Licensor is a member of a collecting society that administers\n        voluntary licensing schemes, via that society, from any exercise\n        by You of the rights granted under this License.\n\nThe above rights may be exercised in all media and formats whether now\nknown or hereafter devised. The above rights include the right to make\nsuch modifications as are technically necessary to exercise the rights in\nother media and formats. Subject to Section 8(f), all rights not expressly\ngranted by Licensor are hereby reserved.\n\n4. Restrictions. The license granted in Section 3 above is expressly made\nsubject to and limited by the following restrictions:\n\n a. You may Distribute or Publicly Perform the Work only under the terms\n    of this License. You must include a copy of, or the Uniform Resource\n    Identifier (URI) for, this License with every copy of the Work You\n    Distribute or Publicly Perform. You may not offer or impose any terms\n    on the Work that restrict the terms of this License or the ability of\n    the recipient of the Work to exercise the rights granted to that\n    recipient under the terms of the License. You may not sublicense the\n    Work. You must keep intact all notices that refer to this License and\n    to the disclaimer of warranties with every copy of the Work You\n    Distribute or Publicly Perform. When You Distribute or Publicly\n    Perform the Work, You may not impose any effective technological\n    measures on the Work that restrict the ability of a recipient of the\n    Work from You to exercise the rights granted to that recipient under\n    the terms of the License. This Section 4(a) applies to the Work as\n    incorporated in a Collection, but this does not require the Collection\n    apart from the Work itself to be made subject to the terms of this\n    License. If You create a Collection, upon notice from any Licensor You\n    must, to the extent practicable, remove from the Collection any credit\n    as required by Section 4(c), as requested. If You create an\n    Adaptation, upon notice from any Licensor You must, to the extent\n    practicable, remove from the Adaptation any credit as required by\n    Section 4(c), as requested.\n b. You may Distribute or Publicly Perform an Adaptation only under the\n    terms of: (i) this License; (ii) a later version of this License with\n    the same License Elements as this License; (iii) a Creative Commons\n    jurisdiction license (either this or a later license version) that\n    contains the same License Elements as this License (e.g.,\n    Attribution-ShareAlike 3.0 US)); (iv) a Creative Commons Compatible\n    License. If you license the Adaptation under one of the licenses\n    mentioned in (iv), you must comply with the terms of that license. If\n    you license the Adaptation under the terms of any of the licenses\n    mentioned in (i), (ii) or (iii) (the "Applicable License"), you must\n    comply with the terms of the Applicable License generally and the\n    following provisions: (I) You must include a copy of, or the URI for,\n    the Applicable License with every copy of each Adaptation You\n    Distribute or Publicly Perform; (II) You may not offer or impose any\n    terms on the Adaptation that restrict the terms of the Applicable\n    License or the ability of the recipient of the Adaptation to exercise\n    the rights granted to that recipient under the terms of the Applicable\n    License; (III) You must keep intact all notices that refer to the\n    Applicable License and to the disclaimer of warranties with every copy\n    of the Work as included in the Adaptation You Distribute or Publicly\n    Perform; (IV) when You Distribute or Publicly Perform the Adaptation,\n    You may not impose any effective technological measures on the\n    Adaptation that restrict the ability of a recipient of the Adaptation\n    from You to exercise the rights granted to that recipient under the\n    terms of the Applicable License. This Section 4(b) applies to the\n    Adaptation as incorporated in a Collection, but this does not require\n    the Collection apart from the Adaptation itself to be made subject to\n    the terms of the Applicable License.\n c. If You Distribute, or Publicly Perform the Work or any Adaptations or\n    Collections, You must, unless a request has been made pursuant to\n    Section 4(a), keep intact all copyright notices for the Work and\n    provide, reasonable to the medium or means You are utilizing: (i) the\n    name of the Original Author (or pseudonym, if applicable) if supplied,\n    and/or if the Original Author and/or Licensor designate another party\n    or parties (e.g., a sponsor institute, publishing entity, journal) for\n    attribution ("Attribution Parties") in Licensor\'s copyright notice,\n    terms of service or by other reasonable means, the name of such party\n    or parties; (ii) the title of the Work if supplied; (iii) to the\n    extent reasonably practicable, the URI, if any, that Licensor\n    specifies to be associated with the Work, unless such URI does not\n    refer to the copyright notice or licensing information for the Work;\n    and (iv) , consistent with Ssection 3(b), in the case of an\n    Adaptation, a credit identifying the use of the Work in the Adaptation\n    (e.g., "French translation of the Work by Original Author," or\n    "Screenplay based on original Work by Original Author"). The credit\n    required by this Section 4(c) may be implemented in any reasonable\n    manner; provided, however, that in the case of a Adaptation or\n    Collection, at a minimum such credit will appear, if a credit for all\n    contributing authors of the Adaptation or Collection appears, then as\n    part of these credits and in a manner at least as prominent as the\n    credits for the other contributing authors. For the avoidance of\n    doubt, You may only use the credit required by this Section for the\n    purpose of attribution in the manner set out above and, by exercising\n    Your rights under this License, You may not implicitly or explicitly\n    assert or imply any connection with, sponsorship or endorsement by the\n    Original Author, Licensor and/or Attribution Parties, as appropriate,\n    of You or Your use of the Work, without the separate, express prior\n    written permission of the Original Author, Licensor and/or Attribution\n    Parties.\n d. Except as otherwise agreed in writing by the Licensor or as may be\n    otherwise permitted by applicable law, if You Reproduce, Distribute or\n    Publicly Perform the Work either by itself or as part of any\n    Adaptations or Collections, You must not distort, mutilate, modify or\n    take other derogatory action in relation to the Work which would be\n    prejudicial to the Original Author\'s honor or reputation. Licensor\n    agrees that in those jurisdictions (e.g. Japan), in which any exercise\n    of the right granted in Section 3(b) of this License (the right to\n    make Adaptations) would be deemed to be a distortion, mutilation,\n    modification or other derogatory action prejudicial to the Original\n    Author\'s honor and reputation, the Licensor will waive or not assert,\n    as appropriate, this Section, to the fullest extent permitted by the\n    applicable national law, to enable You to reasonably exercise Your\n    right under Section 3(b) of this License (right to make Adaptations)\n    but not otherwise.\n\n5. Representations, Warranties and Disclaimer\n\nUNLESS OTHERWISE MUTUALLY AGREED TO BY THE PARTIES IN WRITING, LICENSOR\nOFFERS THE WORK AS-IS AND MAKES NO REPRESENTATIONS OR WARRANTIES OF ANY\nKIND CONCERNING THE WORK, EXPRESS, IMPLIED, STATUTORY OR OTHERWISE,\nINCLUDING, WITHOUT LIMITATION, WARRANTIES OF TITLE, MERCHANTIBILITY,\nFITNESS FOR A PARTICULAR PURPOSE, NONINFRINGEMENT, OR THE ABSENCE OF\nLATENT OR OTHER DEFECTS, ACCURACY, OR THE PRESENCE OF ABSENCE OF ERRORS,\nWHETHER OR NOT DISCOVERABLE. SOME JURISDICTIONS DO NOT ALLOW THE EXCLUSION\nOF IMPLIED WARRANTIES, SO SUCH EXCLUSION MAY NOT APPLY TO YOU.\n\n6. Limitation on Liability. EXCEPT TO THE EXTENT REQUIRED BY APPLICABLE\nLAW, IN NO EVENT WILL LICENSOR BE LIABLE TO YOU ON ANY LEGAL THEORY FOR\nANY SPECIAL, INCIDENTAL, CONSEQUENTIAL, PUNITIVE OR EXEMPLARY DAMAGES\nARISING OUT OF THIS LICENSE OR THE USE OF THE WORK, EVEN IF LICENSOR HAS\nBEEN ADVISED OF THE POSSIBILITY OF SUCH DAMAGES.\n\n7. Termination\n\n a. This License and the rights granted hereunder will terminate\n    automatically upon any breach by You of the terms of this License.\n    Individuals or entities who have received Adaptations or Collections\n    from You under this License, however, will not have their licenses\n    terminated provided such individuals or entities remain in full\n    compliance with those licenses. Sections 1, 2, 5, 6, 7, and 8 will\n    survive any termination of this License.\n b. Subject to the above terms and conditions, the license granted here is\n    perpetual (for the duration of the applicable copyright in the Work).\n    Notwithstanding the above, Licensor reserves the right to release the\n    Work under different license terms or to stop distributing the Work at\n    any time; provided, however that any such election will not serve to\n    withdraw this License (or any other license that has been, or is\n    required to be, granted under the terms of this License), and this\n    License will continue in full force and effect unless terminated as\n    stated above.\n\n8. Miscellaneous\n\n a. Each time You Distribute or Publicly Perform the Work or a Collection,\n    the Licensor offers to the recipient a license to the Work on the same\n    terms and conditions as the license granted to You under this License.\n b. Each time You Distribute or Publicly Perform an Adaptation, Licensor\n    offers to the recipient a license to the original Work on the same\n    terms and conditions as the license granted to You under this License.\n c. If any provision of this License is invalid or unenforceable under\n    applicable law, it shall not affect the validity or enforceability of\n    the remainder of the terms of this License, and without further action\n    by the parties to this agreement, such provision shall be reformed to\n    the minimum extent necessary to make such provision valid and\n    enforceable.\n d. No term or provision of this License shall be deemed waived and no\n    breach consented to unless such waiver or consent shall be in writing\n    and signed by the party to be charged with such waiver or consent.\n e. This License constitutes the entire agreement between the parties with\n    respect to the Work licensed here. There are no understandings,\n    agreements or representations with respect to the Work not specified\n    here. Licensor shall not be bound by any additional provisions that\n    may appear in any communication from You. This License may not be\n    modified without the mutual written agreement of the Licensor and You.\n f. The rights granted under, and the subject matter referenced, in this\n    License were drafted utilizing the terminology of the Berne Convention\n    for the Protection of Literary and Artistic Works (as amended on\n    September 28, 1979), the Rome Convention of 1961, the WIPO Copyright\n    Treaty of 1996, the WIPO Performances and Phonograms Treaty of 1996\n    and the Universal Copyright Convention (as revised on July 24, 1971).\n    These rights and subject matter take effect in the relevant\n    jurisdiction in which the License terms are sought to be enforced\n    according to the corresponding provisions of the implementation of\n    those treaty provisions in the applicable national law. If the\n    standard suite of rights granted under applicable copyright law\n    includes additional rights not granted under this License, such\n    additional rights are deemed to be included in the License; this\n    License is not intended to restrict the license of any rights under\n    applicable law.\n\n\nCreative Commons Notice\n\n    Creative Commons is not a party to this License, and makes no warranty\n    whatsoever in connection with the Work. Creative Commons will not be\n    liable to You or any party on any legal theory for any damages\n    whatsoever, including without limitation any general, special,\n    incidental or consequential damages arising in connection to this\n    license. Notwithstanding the foregoing two (2) sentences, if Creative\n    Commons has expressly identified itself as the Licensor hereunder, it\n    shall have all rights and obligations of Licensor.\n\n    Except for the limited purpose of indicating to the public that the\n    Work is licensed under the CCPL, Creative Commons does not authorize\n    the use by either party of the trademark "Creative Commons" or any\n    related trademark or logo of Creative Commons without the prior\n    written consent of Creative Commons. Any permitted use will be in\n    compliance with Creative Commons\' then-current trademark usage\n    guidelines, as may be published on its website or otherwise made\n    available upon request from time to time. For the avoidance of doubt,\n    this trademark restriction does not form part of the License.\n\n    Creative Commons may be contacted at https://creativecommons.org/.'

GPL_3_0_TEXT = '                    GNU GENERAL PUBLIC LICENSE\n                       Version 3, 29 June 2007\n\n Copyright (C) 2007 Free Software Foundation, Inc. <https://fsf.org/>\n Everyone is permitted to copy and distribute verbatim copies\n of this license document, but changing it is not allowed.\n\n                            Preamble\n\n  The GNU General Public License is a free, copyleft license for\nsoftware and other kinds of works.\n\n  The licenses for most software and other practical works are designed\nto take away your freedom to share and change the works.  By contrast,\nthe GNU General Public License is intended to guarantee your freedom to\nshare and change all versions of a program--to make sure it remains free\nsoftware for all its users.  We, the Free Software Foundation, use the\nGNU General Public License for most of our software; it applies also to\nany other work released this way by its authors.  You can apply it to\nyour programs, too.\n\n  When we speak of free software, we are referring to freedom, not\nprice.  Our General Public Licenses are designed to make sure that you\nhave the freedom to distribute copies of free software (and charge for\nthem if you wish), that you receive source code or can get it if you\nwant it, that you can change the software or use pieces of it in new\nfree programs, and that you know you can do these things.\n\n  To protect your rights, we need to prevent others from denying you\nthese rights or asking you to surrender the rights.  Therefore, you have\ncertain responsibilities if you distribute copies of the software, or if\nyou modify it: responsibilities to respect the freedom of others.\n\n  For example, if you distribute copies of such a program, whether\ngratis or for a fee, you must pass on to the recipients the same\nfreedoms that you received.  You must make sure that they, too, receive\nor can get the source code.  And you must show them these terms so they\nknow their rights.\n\n  Developers that use the GNU GPL protect your rights with two steps:\n(1) assert copyright on the software, and (2) offer you this License\ngiving you legal permission to copy, distribute and/or modify it.\n\n  For the developers\' and authors\' protection, the GPL clearly explains\nthat there is no warranty for this free software.  For both users\' and\nauthors\' sake, the GPL requires that modified versions be marked as\nchanged, so that their problems will not be attributed erroneously to\nauthors of previous versions.\n\n  Some devices are designed to deny users access to install or run\nmodified versions of the software inside them, although the manufacturer\ncan do so.  This is fundamentally incompatible with the aim of\nprotecting users\' freedom to change the software.  The systematic\npattern of such abuse occurs in the area of products for individuals to\nuse, which is precisely where it is most unacceptable.  Therefore, we\nhave designed this version of the GPL to prohibit the practice for those\nproducts.  If such problems arise substantially in other domains, we\nstand ready to extend this provision to those domains in future versions\nof the GPL, as needed to protect the freedom of users.\n\n  Finally, every program is threatened constantly by software patents.\nStates should not allow patents to restrict development and use of\nsoftware on general-purpose computers, but in those that do, we wish to\navoid the special danger that patents applied to a free program could\nmake it effectively proprietary.  To prevent this, the GPL assures that\npatents cannot be used to render the program non-free.\n\n  The precise terms and conditions for copying, distribution and\nmodification follow.\n\n                       TERMS AND CONDITIONS\n\n  0. Definitions.\n\n  "This License" refers to version 3 of the GNU General Public License.\n\n  "Copyright" also means copyright-like laws that apply to other kinds of\nworks, such as semiconductor masks.\n\n  "The Program" refers to any copyrightable work licensed under this\nLicense.  Each licensee is addressed as "you".  "Licensees" and\n"recipients" may be individuals or organizations.\n\n  To "modify" a work means to copy from or adapt all or part of the work\nin a fashion requiring copyright permission, other than the making of an\nexact copy.  The resulting work is called a "modified version" of the\nearlier work or a work "based on" the earlier work.\n\n  A "covered work" means either the unmodified Program or a work based\non the Program.\n\n  To "propagate" a work means to do anything with it that, without\npermission, would make you directly or secondarily liable for\ninfringement under applicable copyright law, except executing it on a\ncomputer or modifying a private copy.  Propagation includes copying,\ndistribution (with or without modification), making available to the\npublic, and in some countries other activities as well.\n\n  To "convey" a work means any kind of propagation that enables other\nparties to make or receive copies.  Mere interaction with a user through\na computer network, with no transfer of a copy, is not conveying.\n\n  An interactive user interface displays "Appropriate Legal Notices"\nto the extent that it includes a convenient and prominently visible\nfeature that (1) displays an appropriate copyright notice, and (2)\ntells the user that there is no warranty for the work (except to the\nextent that warranties are provided), that licensees may convey the\nwork under this License, and how to view a copy of this License.  If\nthe interface presents a list of user commands or options, such as a\nmenu, a prominent item in the list meets this criterion.\n\n  1. Source Code.\n\n  The "source code" for a work means the preferred form of the work\nfor making modifications to it.  "Object code" means any non-source\nform of a work.\n\n  A "Standard Interface" means an interface that either is an official\nstandard defined by a recognized standards body, or, in the case of\ninterfaces specified for a particular programming language, one that\nis widely used among developers working in that language.\n\n  The "System Libraries" of an executable work include anything, other\nthan the work as a whole, that (a) is included in the normal form of\npackaging a Major Component, but which is not part of that Major\nComponent, and (b) serves only to enable use of the work with that\nMajor Component, or to implement a Standard Interface for which an\nimplementation is available to the public in source code form.  A\n"Major Component", in this context, means a major essential component\n(kernel, window system, and so on) of the specific operating system\n(if any) on which the executable work runs, or a compiler used to\nproduce the work, or an object code interpreter used to run it.\n\n  The "Corresponding Source" for a work in object code form means all\nthe source code needed to generate, install, and (for an executable\nwork) run the object code and to modify the work, including scripts to\ncontrol those activities.  However, it does not include the work\'s\nSystem Libraries, or general-purpose tools or generally available free\nprograms which are used unmodified in performing those activities but\nwhich are not part of the work.  For example, Corresponding Source\nincludes interface definition files associated with source files for\nthe work, and the source code for shared libraries and dynamically\nlinked subprograms that the work is specifically designed to require,\nsuch as by intimate data communication or control flow between those\nsubprograms and other parts of the work.\n\n  The Corresponding Source need not include anything that users\ncan regenerate automatically from other parts of the Corresponding\nSource.\n\n  The Corresponding Source for a work in source code form is that\nsame work.\n\n  2. Basic Permissions.\n\n  All rights granted under this License are granted for the term of\ncopyright on the Program, and are irrevocable provided the stated\nconditions are met.  This License explicitly affirms your unlimited\npermission to run the unmodified Program.  The output from running a\ncovered work is covered by this License only if the output, given its\ncontent, constitutes a covered work.  This License acknowledges your\nrights of fair use or other equivalent, as provided by copyright law.\n\n  You may make, run and propagate covered works that you do not\nconvey, without conditions so long as your license otherwise remains\nin force.  You may convey covered works to others for the sole purpose\nof having them make modifications exclusively for you, or provide you\nwith facilities for running those works, provided that you comply with\nthe terms of this License in conveying all material for which you do\nnot control copyright.  Those thus making or running the covered works\nfor you must do so exclusively on your behalf, under your direction\nand control, on terms that prohibit them from making any copies of\nyour copyrighted material outside their relationship with you.\n\n  Conveying under any other circumstances is permitted solely under\nthe conditions stated below.  Sublicensing is not allowed; section 10\nmakes it unnecessary.\n\n  3. Protecting Users\' Legal Rights From Anti-Circumvention Law.\n\n  No covered work shall be deemed part of an effective technological\nmeasure under any applicable law fulfilling obligations under article\n11 of the WIPO copyright treaty adopted on 20 December 1996, or\nsimilar laws prohibiting or restricting circumvention of such\nmeasures.\n\n  When you convey a covered work, you waive any legal power to forbid\ncircumvention of technological measures to the extent such circumvention\nis effected by exercising rights under this License with respect to\nthe covered work, and you disclaim any intention to limit operation or\nmodification of the work as a means of enforcing, against the work\'s\nusers, your or third parties\' legal rights to forbid circumvention of\ntechnological measures.\n\n  4. Conveying Verbatim Copies.\n\n  You may convey verbatim copies of the Program\'s source code as you\nreceive it, in any medium, provided that you conspicuously and\nappropriately publish on each copy an appropriate copyright notice;\nkeep intact all notices stating that this License and any\nnon-permissive terms added in accord with section 7 apply to the code;\nkeep intact all notices of the absence of any warranty; and give all\nrecipients a copy of this License along with the Program.\n\n  You may charge any price or no price for each copy that you convey,\nand you may offer support or warranty protection for a fee.\n\n  5. Conveying Modified Source Versions.\n\n  You may convey a work based on the Program, or the modifications to\nproduce it from the Program, in the form of source code under the\nterms of section 4, provided that you also meet all of these conditions:\n\n    a) The work must carry prominent notices stating that you modified\n    it, and giving a relevant date.\n\n    b) The work must carry prominent notices stating that it is\n    released under this License and any conditions added under section\n    7.  This requirement modifies the requirement in section 4 to\n    "keep intact all notices".\n\n    c) You must license the entire work, as a whole, under this\n    License to anyone who comes into possession of a copy.  This\n    License will therefore apply, along with any applicable section 7\n    additional terms, to the whole of the work, and all its parts,\n    regardless of how they are packaged.  This License gives no\n    permission to license the work in any other way, but it does not\n    invalidate such permission if you have separately received it.\n\n    d) If the work has interactive user interfaces, each must display\n    Appropriate Legal Notices; however, if the Program has interactive\n    interfaces that do not display Appropriate Legal Notices, your\n    work need not make them do so.\n\n  A compilation of a covered work with other separate and independent\nworks, which are not by their nature extensions of the covered work,\nand which are not combined with it such as to form a larger program,\nin or on a volume of a storage or distribution medium, is called an\n"aggregate" if the compilation and its resulting copyright are not\nused to limit the access or legal rights of the compilation\'s users\nbeyond what the individual works permit.  Inclusion of a covered work\nin an aggregate does not cause this License to apply to the other\nparts of the aggregate.\n\n  6. Conveying Non-Source Forms.\n\n  You may convey a covered work in object code form under the terms\nof sections 4 and 5, provided that you also convey the\nmachine-readable Corresponding Source under the terms of this License,\nin one of these ways:\n\n    a) Convey the object code in, or embodied in, a physical product\n    (including a physical distribution medium), accompanied by the\n    Corresponding Source fixed on a durable physical medium\n    customarily used for software interchange.\n\n    b) Convey the object code in, or embodied in, a physical product\n    (including a physical distribution medium), accompanied by a\n    written offer, valid for at least three years and valid for as\n    long as you offer spare parts or customer support for that product\n    model, to give anyone who possesses the object code either (1) a\n    copy of the Corresponding Source for all the software in the\n    product that is covered by this License, on a durable physical\n    medium customarily used for software interchange, for a price no\n    more than your reasonable cost of physically performing this\n    conveying of source, or (2) access to copy the\n    Corresponding Source from a network server at no charge.\n\n    c) Convey individual copies of the object code with a copy of the\n    written offer to provide the Corresponding Source.  This\n    alternative is allowed only occasionally and noncommercially, and\n    only if you received the object code with such an offer, in accord\n    with subsection 6b.\n\n    d) Convey the object code by offering access from a designated\n    place (gratis or for a charge), and offer equivalent access to the\n    Corresponding Source in the same way through the same place at no\n    further charge.  You need not require recipients to copy the\n    Corresponding Source along with the object code.  If the place to\n    copy the object code is a network server, the Corresponding Source\n    may be on a different server (operated by you or a third party)\n    that supports equivalent copying facilities, provided you maintain\n    clear directions next to the object code saying where to find the\n    Corresponding Source.  Regardless of what server hosts the\n    Corresponding Source, you remain obligated to ensure that it is\n    available for as long as needed to satisfy these requirements.\n\n    e) Convey the object code using peer-to-peer transmission, provided\n    you inform other peers where the object code and Corresponding\n    Source of the work are being offered to the general public at no\n    charge under subsection 6d.\n\n  A separable portion of the object code, whose source code is excluded\nfrom the Corresponding Source as a System Library, need not be\nincluded in conveying the object code work.\n\n  A "User Product" is either (1) a "consumer product", which means any\ntangible personal property which is normally used for personal, family,\nor household purposes, or (2) anything designed or sold for incorporation\ninto a dwelling.  In determining whether a product is a consumer product,\ndoubtful cases shall be resolved in favor of coverage.  For a particular\nproduct received by a particular user, "normally used" refers to a\ntypical or common use of that class of product, regardless of the status\nof the particular user or of the way in which the particular user\nactually uses, or expects or is expected to use, the product.  A product\nis a consumer product regardless of whether the product has substantial\ncommercial, industrial or non-consumer uses, unless such uses represent\nthe only significant mode of use of the product.\n\n  "Installation Information" for a User Product means any methods,\nprocedures, authorization keys, or other information required to install\nand execute modified versions of a covered work in that User Product from\na modified version of its Corresponding Source.  The information must\nsuffice to ensure that the continued functioning of the modified object\ncode is in no case prevented or interfered with solely because\nmodification has been made.\n\n  If you convey an object code work under this section in, or with, or\nspecifically for use in, a User Product, and the conveying occurs as\npart of a transaction in which the right of possession and use of the\nUser Product is transferred to the recipient in perpetuity or for a\nfixed term (regardless of how the transaction is characterized), the\nCorresponding Source conveyed under this section must be accompanied\nby the Installation Information.  But this requirement does not apply\nif neither you nor any third party retains the ability to install\nmodified object code on the User Product (for example, the work has\nbeen installed in ROM).\n\n  The requirement to provide Installation Information does not include a\nrequirement to continue to provide support service, warranty, or updates\nfor a work that has been modified or installed by the recipient, or for\nthe User Product in which it has been modified or installed.  Access to a\nnetwork may be denied when the modification itself materially and\nadversely affects the operation of the network or violates the rules and\nprotocols for communication across the network.\n\n  Corresponding Source conveyed, and Installation Information provided,\nin accord with this section must be in a format that is publicly\ndocumented (and with an implementation available to the public in\nsource code form), and must require no special password or key for\nunpacking, reading or copying.\n\n  7. Additional Terms.\n\n  "Additional permissions" are terms that supplement the terms of this\nLicense by making exceptions from one or more of its conditions.\nAdditional permissions that are applicable to the entire Program shall\nbe treated as though they were included in this License, to the extent\nthat they are valid under applicable law.  If additional permissions\napply only to part of the Program, that part may be used separately\nunder those permissions, but the entire Program remains governed by\nthis License without regard to the additional permissions.\n\n  When you convey a copy of a covered work, you may at your option\nremove any additional permissions from that copy, or from any part of\nit.  (Additional permissions may be written to require their own\nremoval in certain cases when you modify the work.)  You may place\nadditional permissions on material, added by you to a covered work,\nfor which you have or can give appropriate copyright permission.\n\n  Notwithstanding any other provision of this License, for material you\nadd to a covered work, you may (if authorized by the copyright holders of\nthat material) supplement the terms of this License with terms:\n\n    a) Disclaiming warranty or limiting liability differently from the\n    terms of sections 15 and 16 of this License; or\n\n    b) Requiring preservation of specified reasonable legal notices or\n    author attributions in that material or in the Appropriate Legal\n    Notices displayed by works containing it; or\n\n    c) Prohibiting misrepresentation of the origin of that material, or\n    requiring that modified versions of such material be marked in\n    reasonable ways as different from the original version; or\n\n    d) Limiting the use for publicity purposes of names of licensors or\n    authors of the material; or\n\n    e) Declining to grant rights under trademark law for use of some\n    trade names, trademarks, or service marks; or\n\n    f) Requiring indemnification of licensors and authors of that\n    material by anyone who conveys the material (or modified versions of\n    it) with contractual assumptions of liability to the recipient, for\n    any liability that these contractual assumptions directly impose on\n    those licensors and authors.\n\n  All other non-permissive additional terms are considered "further\nrestrictions" within the meaning of section 10.  If the Program as you\nreceived it, or any part of it, contains a notice stating that it is\ngoverned by this License along with a term that is a further\nrestriction, you may remove that term.  If a license document contains\na further restriction but permits relicensing or conveying under this\nLicense, you may add to a covered work material governed by the terms\nof that license document, provided that the further restriction does\nnot survive such relicensing or conveying.\n\n  If you add terms to a covered work in accord with this section, you\nmust place, in the relevant source files, a statement of the\nadditional terms that apply to those files, or a notice indicating\nwhere to find the applicable terms.\n\n  Additional terms, permissive or non-permissive, may be stated in the\nform of a separately written license, or stated as exceptions;\nthe above requirements apply either way.\n\n  8. Termination.\n\n  You may not propagate or modify a covered work except as expressly\nprovided under this License.  Any attempt otherwise to propagate or\nmodify it is void, and will automatically terminate your rights under\nthis License (including any patent licenses granted under the third\nparagraph of section 11).\n\n  However, if you cease all violation of this License, then your\nlicense from a particular copyright holder is reinstated (a)\nprovisionally, unless and until the copyright holder explicitly and\nfinally terminates your license, and (b) permanently, if the copyright\nholder fails to notify you of the violation by some reasonable means\nprior to 60 days after the cessation.\n\n  Moreover, your license from a particular copyright holder is\nreinstated permanently if the copyright holder notifies you of the\nviolation by some reasonable means, this is the first time you have\nreceived notice of violation of this License (for any work) from that\ncopyright holder, and you cure the violation prior to 30 days after\nyour receipt of the notice.\n\n  Termination of your rights under this section does not terminate the\nlicenses of parties who have received copies or rights from you under\nthis License.  If your rights have been terminated and not permanently\nreinstated, you do not qualify to receive new licenses for the same\nmaterial under section 10.\n\n  9. Acceptance Not Required for Having Copies.\n\n  You are not required to accept this License in order to receive or\nrun a copy of the Program.  Ancillary propagation of a covered work\noccurring solely as a consequence of using peer-to-peer transmission\nto receive a copy likewise does not require acceptance.  However,\nnothing other than this License grants you permission to propagate or\nmodify any covered work.  These actions infringe copyright if you do\nnot accept this License.  Therefore, by modifying or propagating a\ncovered work, you indicate your acceptance of this License to do so.\n\n  10. Automatic Licensing of Downstream Recipients.\n\n  Each time you convey a covered work, the recipient automatically\nreceives a license from the original licensors, to run, modify and\npropagate that work, subject to this License.  You are not responsible\nfor enforcing compliance by third parties with this License.\n\n  An "entity transaction" is a transaction transferring control of an\norganization, or substantially all assets of one, or subdividing an\norganization, or merging organizations.  If propagation of a covered\nwork results from an entity transaction, each party to that\ntransaction who receives a copy of the work also receives whatever\nlicenses to the work the party\'s predecessor in interest had or could\ngive under the previous paragraph, plus a right to possession of the\nCorresponding Source of the work from the predecessor in interest, if\nthe predecessor has it or can get it with reasonable efforts.\n\n  You may not impose any further restrictions on the exercise of the\nrights granted or affirmed under this License.  For example, you may\nnot impose a license fee, royalty, or other charge for exercise of\nrights granted under this License, and you may not initiate litigation\n(including a cross-claim or counterclaim in a lawsuit) alleging that\nany patent claim is infringed by making, using, selling, offering for\nsale, or importing the Program or any portion of it.\n\n  11. Patents.\n\n  A "contributor" is a copyright holder who authorizes use under this\nLicense of the Program or a work on which the Program is based.  The\nwork thus licensed is called the contributor\'s "contributor version".\n\n  A contributor\'s "essential patent claims" are all patent claims\nowned or controlled by the contributor, whether already acquired or\nhereafter acquired, that would be infringed by some manner, permitted\nby this License, of making, using, or selling its contributor version,\nbut do not include claims that would be infringed only as a\nconsequence of further modification of the contributor version.  For\npurposes of this definition, "control" includes the right to grant\npatent sublicenses in a manner consistent with the requirements of\nthis License.\n\n  Each contributor grants you a non-exclusive, worldwide, royalty-free\npatent license under the contributor\'s essential patent claims, to\nmake, use, sell, offer for sale, import and otherwise run, modify and\npropagate the contents of its contributor version.\n\n  In the following three paragraphs, a "patent license" is any express\nagreement or commitment, however denominated, not to enforce a patent\n(such as an express permission to practice a patent or covenant not to\nsue for patent infringement).  To "grant" such a patent license to a\nparty means to make such an agreement or commitment not to enforce a\npatent against the party.\n\n  If you convey a covered work, knowingly relying on a patent license,\nand the Corresponding Source of the work is not available for anyone\nto copy, free of charge and under the terms of this License, through a\npublicly available network server or other readily accessible means,\nthen you must either (1) cause the Corresponding Source to be so\navailable, or (2) arrange to deprive yourself of the benefit of the\npatent license for this particular work, or (3) arrange, in a manner\nconsistent with the requirements of this License, to extend the patent\nlicense to downstream recipients.  "Knowingly relying" means you have\nactual knowledge that, but for the patent license, your conveying the\ncovered work in a country, or your recipient\'s use of the covered work\nin a country, would infringe one or more identifiable patents in that\ncountry that you have reason to believe are valid.\n\n  If, pursuant to or in connection with a single transaction or\narrangement, you convey, or propagate by procuring conveyance of, a\ncovered work, and grant a patent license to some of the parties\nreceiving the covered work authorizing them to use, propagate, modify\nor convey a specific copy of the covered work, then the patent license\nyou grant is automatically extended to all recipients of the covered\nwork and works based on it.\n\n  A patent license is "discriminatory" if it does not include within\nthe scope of its coverage, prohibits the exercise of, or is\nconditioned on the non-exercise of one or more of the rights that are\nspecifically granted under this License.  You may not convey a covered\nwork if you are a party to an arrangement with a third party that is\nin the business of distributing software, under which you make payment\nto the third party based on the extent of your activity of conveying\nthe work, and under which the third party grants, to any of the\nparties who would receive the covered work from you, a discriminatory\npatent license (a) in connection with copies of the covered work\nconveyed by you (or copies made from those copies), or (b) primarily\nfor and in connection with specific products or compilations that\ncontain the covered work, unless you entered into that arrangement,\nor that patent license was granted, prior to 28 March 2007.\n\n  Nothing in this License shall be construed as excluding or limiting\nany implied license or other defenses to infringement that may\notherwise be available to you under applicable patent law.\n\n  12. No Surrender of Others\' Freedom.\n\n  If conditions are imposed on you (whether by court order, agreement or\notherwise) that contradict the conditions of this License, they do not\nexcuse you from the conditions of this License.  If you cannot convey a\ncovered work so as to satisfy simultaneously your obligations under this\nLicense and any other pertinent obligations, then as a consequence you may\nnot convey it at all.  For example, if you agree to terms that obligate you\nto collect a royalty for further conveying from those to whom you convey\nthe Program, the only way you could satisfy both those terms and this\nLicense would be to refrain entirely from conveying the Program.\n\n  13. Use with the GNU Affero General Public License.\n\n  Notwithstanding any other provision of this License, you have\npermission to link or combine any covered work with a work licensed\nunder version 3 of the GNU Affero General Public License into a single\ncombined work, and to convey the resulting work.  The terms of this\nLicense will continue to apply to the part which is the covered work,\nbut the special requirements of the GNU Affero General Public License,\nsection 13, concerning interaction through a network will apply to the\ncombination as such.\n\n  14. Revised Versions of this License.\n\n  The Free Software Foundation may publish revised and/or new versions of\nthe GNU General Public License from time to time.  Such new versions will\nbe similar in spirit to the present version, but may differ in detail to\naddress new problems or concerns.\n\n  Each version is given a distinguishing version number.  If the\nProgram specifies that a certain numbered version of the GNU General\nPublic License "or any later version" applies to it, you have the\noption of following the terms and conditions either of that numbered\nversion or of any later version published by the Free Software\nFoundation.  If the Program does not specify a version number of the\nGNU General Public License, you may choose any version ever published\nby the Free Software Foundation.\n\n  If the Program specifies that a proxy can decide which future\nversions of the GNU General Public License can be used, that proxy\'s\npublic statement of acceptance of a version permanently authorizes you\nto choose that version for the Program.\n\n  Later license versions may give you additional or different\npermissions.  However, no additional obligations are imposed on any\nauthor or copyright holder as a result of your choosing to follow a\nlater version.\n\n  15. Disclaimer of Warranty.\n\n  THERE IS NO WARRANTY FOR THE PROGRAM, TO THE EXTENT PERMITTED BY\nAPPLICABLE LAW.  EXCEPT WHEN OTHERWISE STATED IN WRITING THE COPYRIGHT\nHOLDERS AND/OR OTHER PARTIES PROVIDE THE PROGRAM "AS IS" WITHOUT WARRANTY\nOF ANY KIND, EITHER EXPRESSED OR IMPLIED, INCLUDING, BUT NOT LIMITED TO,\nTHE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR\nPURPOSE.  THE ENTIRE RISK AS TO THE QUALITY AND PERFORMANCE OF THE PROGRAM\nIS WITH YOU.  SHOULD THE PROGRAM PROVE DEFECTIVE, YOU ASSUME THE COST OF\nALL NECESSARY SERVICING, REPAIR OR CORRECTION.\n\n  16. Limitation of Liability.\n\n  IN NO EVENT UNLESS REQUIRED BY APPLICABLE LAW OR AGREED TO IN WRITING\nWILL ANY COPYRIGHT HOLDER, OR ANY OTHER PARTY WHO MODIFIES AND/OR CONVEYS\nTHE PROGRAM AS PERMITTED ABOVE, BE LIABLE TO YOU FOR DAMAGES, INCLUDING ANY\nGENERAL, SPECIAL, INCIDENTAL OR CONSEQUENTIAL DAMAGES ARISING OUT OF THE\nUSE OR INABILITY TO USE THE PROGRAM (INCLUDING BUT NOT LIMITED TO LOSS OF\nDATA OR DATA BEING RENDERED INACCURATE OR LOSSES SUSTAINED BY YOU OR THIRD\nPARTIES OR A FAILURE OF THE PROGRAM TO OPERATE WITH ANY OTHER PROGRAMS),\nEVEN IF SUCH HOLDER OR OTHER PARTY HAS BEEN ADVISED OF THE POSSIBILITY OF\nSUCH DAMAGES.\n\n  17. Interpretation of Sections 15 and 16.\n\n  If the disclaimer of warranty and limitation of liability provided\nabove cannot be given local legal effect according to their terms,\nreviewing courts shall apply local law that most closely approximates\nan absolute waiver of all civil liability in connection with the\nProgram, unless a warranty or assumption of liability accompanies a\ncopy of the Program in return for a fee.\n\n                     END OF TERMS AND CONDITIONS\n\n            How to Apply These Terms to Your New Programs\n\n  If you develop a new program, and you want it to be of the greatest\npossible use to the public, the best way to achieve this is to make it\nfree software which everyone can redistribute and change under these terms.\n\n  To do so, attach the following notices to the program.  It is safest\nto attach them to the start of each source file to most effectively\nstate the exclusion of warranty; and each file should have at least\nthe "copyright" line and a pointer to where the full notice is found.\n\n    <one line to give the program\'s name and a brief idea of what it does.>\n    Copyright (C) <year>  <name of author>\n\n    This program is free software: you can redistribute it and/or modify\n    it under the terms of the GNU General Public License as published by\n    the Free Software Foundation, either version 3 of the License, or\n    (at your option) any later version.\n\n    This program is distributed in the hope that it will be useful,\n    but WITHOUT ANY WARRANTY; without even the implied warranty of\n    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the\n    GNU General Public License for more details.\n\n    You should have received a copy of the GNU General Public License\n    along with this program.  If not, see <https://www.gnu.org/licenses/>.\n\nAlso add information on how to contact you by electronic and paper mail.\n\n  If the program does terminal interaction, make it output a short\nnotice like this when it starts in an interactive mode:\n\n    <program>  Copyright (C) <year>  <name of author>\n    This program comes with ABSOLUTELY NO WARRANTY; for details type `show w\'.\n    This is free software, and you are welcome to redistribute it\n    under certain conditions; type `show c\' for details.\n\nThe hypothetical commands `show w\' and `show c\' should show the appropriate\nparts of the General Public License.  Of course, your program\'s commands\nmight be different; for a GUI interface, you would use an "about box".\n\n  You should also get your employer (if you work as a programmer) or school,\nif any, to sign a "copyright disclaimer" for the program, if necessary.\nFor more information on this, and how to apply and follow the GNU GPL, see\n<https://www.gnu.org/licenses/>.\n\n  The GNU General Public License does not permit incorporating your program\ninto proprietary programs.  If your program is a subroutine library, you\nmay consider it more useful to permit linking proprietary applications with\nthe library.  If this is what you want to do, use the GNU Lesser General\nPublic License instead of this License.  But first, please read\n<https://www.gnu.org/licenses/why-not-lgpl.html>.'

LGPL_3_0_TEXT = '                   GNU LESSER GENERAL PUBLIC LICENSE\n                       Version 3, 29 June 2007\n\n Copyright (C) 2007 Free Software Foundation, Inc. <https://fsf.org/>\n Everyone is permitted to copy and distribute verbatim copies\n of this license document, but changing it is not allowed.\n\n\n  This version of the GNU Lesser General Public License incorporates\nthe terms and conditions of version 3 of the GNU General Public\nLicense, supplemented by the additional permissions listed below.\n\n  0. Additional Definitions.\n\n  As used herein, "this License" refers to version 3 of the GNU Lesser\nGeneral Public License, and the "GNU GPL" refers to version 3 of the GNU\nGeneral Public License.\n\n  "The Library" refers to a covered work governed by this License,\nother than an Application or a Combined Work as defined below.\n\n  An "Application" is any work that makes use of an interface provided\nby the Library, but which is not otherwise based on the Library.\nDefining a subclass of a class defined by the Library is deemed a mode\nof using an interface provided by the Library.\n\n  A "Combined Work" is a work produced by combining or linking an\nApplication with the Library.  The particular version of the Library\nwith which the Combined Work was made is also called the "Linked\nVersion".\n\n  The "Minimal Corresponding Source" for a Combined Work means the\nCorresponding Source for the Combined Work, excluding any source code\nfor portions of the Combined Work that, considered in isolation, are\nbased on the Application, and not on the Linked Version.\n\n  The "Corresponding Application Code" for a Combined Work means the\nobject code and/or source code for the Application, including any data\nand utility programs needed for reproducing the Combined Work from the\nApplication, but excluding the System Libraries of the Combined Work.\n\n  1. Exception to Section 3 of the GNU GPL.\n\n  You may convey a covered work under sections 3 and 4 of this License\nwithout being bound by section 3 of the GNU GPL.\n\n  2. Conveying Modified Versions.\n\n  If you modify a copy of the Library, and, in your modifications, a\nfacility refers to a function or data to be supplied by an Application\nthat uses the facility (other than as an argument passed when the\nfacility is invoked), then you may convey a copy of the modified\nversion:\n\n   a) under this License, provided that you make a good faith effort to\n   ensure that, in the event an Application does not supply the\n   function or data, the facility still operates, and performs\n   whatever part of its purpose remains meaningful, or\n\n   b) under the GNU GPL, with none of the additional permissions of\n   this License applicable to that copy.\n\n  3. Object Code Incorporating Material from Library Header Files.\n\n  The object code form of an Application may incorporate material from\na header file that is part of the Library.  You may convey such object\ncode under terms of your choice, provided that, if the incorporated\nmaterial is not limited to numerical parameters, data structure\nlayouts and accessors, or small macros, inline functions and templates\n(ten or fewer lines in length), you do both of the following:\n\n   a) Give prominent notice with each copy of the object code that the\n   Library is used in it and that the Library and its use are\n   covered by this License.\n\n   b) Accompany the object code with a copy of the GNU GPL and this license\n   document.\n\n  4. Combined Works.\n\n  You may convey a Combined Work under terms of your choice that,\ntaken together, effectively do not restrict modification of the\nportions of the Library contained in the Combined Work and reverse\nengineering for debugging such modifications, if you also do each of\nthe following:\n\n   a) Give prominent notice with each copy of the Combined Work that\n   the Library is used in it and that the Library and its use are\n   covered by this License.\n\n   b) Accompany the Combined Work with a copy of the GNU GPL and this license\n   document.\n\n   c) For a Combined Work that displays copyright notices during\n   execution, include the copyright notice for the Library among\n   these notices, as well as a reference directing the user to the\n   copies of the GNU GPL and this license document.\n\n   d) Do one of the following:\n\n       0) Convey the Minimal Corresponding Source under the terms of this\n       License, and the Corresponding Application Code in a form\n       suitable for, and under terms that permit, the user to\n       recombine or relink the Application with a modified version of\n       the Linked Version to produce a modified Combined Work, in the\n       manner specified by section 6 of the GNU GPL for conveying\n       Corresponding Source.\n\n       1) Use a suitable shared library mechanism for linking with the\n       Library.  A suitable mechanism is one that (a) uses at run time\n       a copy of the Library already present on the user\'s computer\n       system, and (b) will operate properly with a modified version\n       of the Library that is interface-compatible with the Linked\n       Version.\n\n   e) Provide Installation Information, but only if you would otherwise\n   be required to provide such information under section 6 of the\n   GNU GPL, and only to the extent that such information is\n   necessary to install and execute a modified version of the\n   Combined Work produced by recombining or relinking the\n   Application with a modified version of the Linked Version. (If\n   you use option 4d0, the Installation Information must accompany\n   the Minimal Corresponding Source and Corresponding Application\n   Code. If you use option 4d1, you must provide the Installation\n   Information in the manner specified by section 6 of the GNU GPL\n   for conveying Corresponding Source.)\n\n  5. Combined Libraries.\n\n  You may place library facilities that are a work based on the\nLibrary side by side in a single library together with other library\nfacilities that are not Applications and are not covered by this\nLicense, and convey such a combined library under terms of your\nchoice, if you do both of the following:\n\n   a) Accompany the combined library with a copy of the same work based\n   on the Library, uncombined with any other library facilities,\n   conveyed under the terms of this License.\n\n   b) Give prominent notice with the combined library that part of it\n   is a work based on the Library, and explaining where to find the\n   accompanying uncombined form of the same work.\n\n  6. Revised Versions of the GNU Lesser General Public License.\n\n  The Free Software Foundation may publish revised and/or new versions\nof the GNU Lesser General Public License from time to time. Such new\nversions will be similar in spirit to the present version, but may\ndiffer in detail to address new problems or concerns.\n\n  Each version is given a distinguishing version number. If the\nLibrary as you received it specifies that a certain numbered version\nof the GNU Lesser General Public License "or any later version"\napplies to it, you have the option of following the terms and\nconditions either of that published version or of any later version\npublished by the Free Software Foundation. If the Library as you\nreceived it does not specify a version number of the GNU Lesser\nGeneral Public License, you may choose any version of the GNU Lesser\nGeneral Public License ever published by the Free Software Foundation.\n\n  If the Library as you received it specifies that a proxy can decide\nwhether future versions of the GNU Lesser General Public License shall\napply, that proxy\'s public statement of acceptance of any version is\npermanent authorization for you to choose that version for the\nLibrary.'

LGPL_2_1_TEXT = '                  GNU LESSER GENERAL PUBLIC LICENSE\n                       Version 2.1, February 1999\n\n Copyright (C) 1991, 1999 Free Software Foundation, Inc.\n <https://fsf.org/>\n Everyone is permitted to copy and distribute verbatim copies\n of this license document, but changing it is not allowed.\n\n[This is the first released version of the Lesser GPL.  It also counts\n as the successor of the GNU Library Public License, version 2, hence\n the version number 2.1.]\n\n                            Preamble\n\n  The licenses for most software are designed to take away your\nfreedom to share and change it.  By contrast, the GNU General Public\nLicenses are intended to guarantee your freedom to share and change\nfree software--to make sure the software is free for all its users.\n\n  This license, the Lesser General Public License, applies to some\nspecially designated software packages--typically libraries--of the\nFree Software Foundation and other authors who decide to use it.  You\ncan use it too, but we suggest you first think carefully about whether\nthis license or the ordinary General Public License is the better\nstrategy to use in any particular case, based on the explanations below.\n\n  When we speak of free software, we are referring to freedom of use,\nnot price.  Our General Public Licenses are designed to make sure that\nyou have the freedom to distribute copies of free software (and charge\nfor this service if you wish); that you receive source code or can get\nit if you want it; that you can change the software and use pieces of\nit in new free programs; and that you are informed that you can do\nthese things.\n\n  To protect your rights, we need to make restrictions that forbid\ndistributors to deny you these rights or to ask you to surrender these\nrights.  These restrictions translate to certain responsibilities for\nyou if you distribute copies of the library or if you modify it.\n\n  For example, if you distribute copies of the library, whether gratis\nor for a fee, you must give the recipients all the rights that we gave\nyou.  You must make sure that they, too, receive or can get the source\ncode.  If you link other code with the library, you must provide\ncomplete object files to the recipients, so that they can relink them\nwith the library after making changes to the library and recompiling\nit.  And you must show them these terms so they know their rights.\n\n  We protect your rights with a two-step method: (1) we copyright the\nlibrary, and (2) we offer you this license, which gives you legal\npermission to copy, distribute and/or modify the library.\n\n  To protect each distributor, we want to make it very clear that\nthere is no warranty for the free library.  Also, if the library is\nmodified by someone else and passed on, the recipients should know\nthat what they have is not the original version, so that the original\nauthor\'s reputation will not be affected by problems that might be\nintroduced by others.\n\x0c\n  Finally, software patents pose a constant threat to the existence of\nany free program.  We wish to make sure that a company cannot\neffectively restrict the users of a free program by obtaining a\nrestrictive license from a patent holder.  Therefore, we insist that\nany patent license obtained for a version of the library must be\nconsistent with the full freedom of use specified in this license.\n\n  Most GNU software, including some libraries, is covered by the\nordinary GNU General Public License.  This license, the GNU Lesser\nGeneral Public License, applies to certain designated libraries, and\nis quite different from the ordinary General Public License.  We use\nthis license for certain libraries in order to permit linking those\nlibraries into non-free programs.\n\n  When a program is linked with a library, whether statically or using\na shared library, the combination of the two is legally speaking a\ncombined work, a derivative of the original library.  The ordinary\nGeneral Public License therefore permits such linking only if the\nentire combination fits its criteria of freedom.  The Lesser General\nPublic License permits more lax criteria for linking other code with\nthe library.\n\n  We call this license the "Lesser" General Public License because it\ndoes Less to protect the user\'s freedom than the ordinary General\nPublic License.  It also provides other free software developers Less\nof an advantage over competing non-free programs.  These disadvantages\nare the reason we use the ordinary General Public License for many\nlibraries.  However, the Lesser license provides advantages in certain\nspecial circumstances.\n\n  For example, on rare occasions, there may be a special need to\nencourage the widest possible use of a certain library, so that it becomes\na de-facto standard.  To achieve this, non-free programs must be\nallowed to use the library.  A more frequent case is that a free\nlibrary does the same job as widely used non-free libraries.  In this\ncase, there is little to gain by limiting the free library to free\nsoftware only, so we use the Lesser General Public License.\n\n  In other cases, permission to use a particular library in non-free\nprograms enables a greater number of people to use a large body of\nfree software.  For example, permission to use the GNU C Library in\nnon-free programs enables many more people to use the whole GNU\noperating system, as well as its variant, the GNU/Linux operating\nsystem.\n\n  Although the Lesser General Public License is Less protective of the\nusers\' freedom, it does ensure that the user of a program that is\nlinked with the Library has the freedom and the wherewithal to run\nthat program using a modified version of the Library.\n\n  The precise terms and conditions for copying, distribution and\nmodification follow.  Pay close attention to the difference between a\n"work based on the library" and a "work that uses the library".  The\nformer contains code derived from the library, whereas the latter must\nbe combined with the library in order to run.\n\x0c\n                  GNU LESSER GENERAL PUBLIC LICENSE\n   TERMS AND CONDITIONS FOR COPYING, DISTRIBUTION AND MODIFICATION\n\n  0. This License Agreement applies to any software library or other\nprogram which contains a notice placed by the copyright holder or\nother authorized party saying it may be distributed under the terms of\nthis Lesser General Public License (also called "this License").\nEach licensee is addressed as "you".\n\n  A "library" means a collection of software functions and/or data\nprepared so as to be conveniently linked with application programs\n(which use some of those functions and data) to form executables.\n\n  The "Library", below, refers to any such software library or work\nwhich has been distributed under these terms.  A "work based on the\nLibrary" means either the Library or any derivative work under\ncopyright law: that is to say, a work containing the Library or a\nportion of it, either verbatim or with modifications and/or translated\nstraightforwardly into another language.  (Hereinafter, translation is\nincluded without limitation in the term "modification".)\n\n  "Source code" for a work means the preferred form of the work for\nmaking modifications to it.  For a library, complete source code means\nall the source code for all modules it contains, plus any associated\ninterface definition files, plus the scripts used to control compilation\nand installation of the library.\n\n  Activities other than copying, distribution and modification are not\ncovered by this License; they are outside its scope.  The act of\nrunning a program using the Library is not restricted, and output from\nsuch a program is covered only if its contents constitute a work based\non the Library (independent of the use of the Library in a tool for\nwriting it).  Whether that is true depends on what the Library does\nand what the program that uses the Library does.\n\n  1. You may copy and distribute verbatim copies of the Library\'s\ncomplete source code as you receive it, in any medium, provided that\nyou conspicuously and appropriately publish on each copy an\nappropriate copyright notice and disclaimer of warranty; keep intact\nall the notices that refer to this License and to the absence of any\nwarranty; and distribute a copy of this License along with the\nLibrary.\n\n  You may charge a fee for the physical act of transferring a copy,\nand you may at your option offer warranty protection in exchange for a\nfee.\n\x0c\n  2. You may modify your copy or copies of the Library or any portion\nof it, thus forming a work based on the Library, and copy and\ndistribute such modifications or work under the terms of Section 1\nabove, provided that you also meet all of these conditions:\n\n    a) The modified work must itself be a software library.\n\n    b) You must cause the files modified to carry prominent notices\n    stating that you changed the files and the date of any change.\n\n    c) You must cause the whole of the work to be licensed at no\n    charge to all third parties under the terms of this License.\n\n    d) If a facility in the modified Library refers to a function or a\n    table of data to be supplied by an application program that uses\n    the facility, other than as an argument passed when the facility\n    is invoked, then you must make a good faith effort to ensure that,\n    in the event an application does not supply such function or\n    table, the facility still operates, and performs whatever part of\n    its purpose remains meaningful.\n\n    (For example, a function in a library to compute square roots has\n    a purpose that is entirely well-defined independent of the\n    application.  Therefore, Subsection 2d requires that any\n    application-supplied function or table used by this function must\n    be optional: if the application does not supply it, the square\n    root function must still compute square roots.)\n\nThese requirements apply to the modified work as a whole.  If\nidentifiable sections of that work are not derived from the Library,\nand can be reasonably considered independent and separate works in\nthemselves, then this License, and its terms, do not apply to those\nsections when you distribute them as separate works.  But when you\ndistribute the same sections as part of a whole which is a work based\non the Library, the distribution of the whole must be on the terms of\nthis License, whose permissions for other licensees extend to the\nentire whole, and thus to each and every part regardless of who wrote\nit.\n\nThus, it is not the intent of this section to claim rights or contest\nyour rights to work written entirely by you; rather, the intent is to\nexercise the right to control the distribution of derivative or\ncollective works based on the Library.\n\nIn addition, mere aggregation of another work not based on the Library\nwith the Library (or with a work based on the Library) on a volume of\na storage or distribution medium does not bring the other work under\nthe scope of this License.\n\n  3. You may opt to apply the terms of the ordinary GNU General Public\nLicense instead of this License to a given copy of the Library.  To do\nthis, you must alter all the notices that refer to this License, so\nthat they refer to the ordinary GNU General Public License, version 2,\ninstead of to this License.  (If a newer version than version 2 of the\nordinary GNU General Public License has appeared, then you can specify\nthat version instead if you wish.)  Do not make any other change in\nthese notices.\n\x0c\n  Once this change is made in a given copy, it is irreversible for\nthat copy, so the ordinary GNU General Public License applies to all\nsubsequent copies and derivative works made from that copy.\n\n  This option is useful when you wish to copy part of the code of\nthe Library into a program that is not a library.\n\n  4. You may copy and distribute the Library (or a portion or\nderivative of it, under Section 2) in object code or executable form\nunder the terms of Sections 1 and 2 above provided that you accompany\nit with the complete corresponding machine-readable source code, which\nmust be distributed under the terms of Sections 1 and 2 above on a\nmedium customarily used for software interchange.\n\n  If distribution of object code is made by offering access to copy\nfrom a designated place, then offering equivalent access to copy the\nsource code from the same place satisfies the requirement to\ndistribute the source code, even though third parties are not\ncompelled to copy the source along with the object code.\n\n  5. A program that contains no derivative of any portion of the\nLibrary, but is designed to work with the Library by being compiled or\nlinked with it, is called a "work that uses the Library".  Such a\nwork, in isolation, is not a derivative work of the Library, and\ntherefore falls outside the scope of this License.\n\n  However, linking a "work that uses the Library" with the Library\ncreates an executable that is a derivative of the Library (because it\ncontains portions of the Library), rather than a "work that uses the\nlibrary".  The executable is therefore covered by this License.\nSection 6 states terms for distribution of such executables.\n\n  When a "work that uses the Library" uses material from a header file\nthat is part of the Library, the object code for the work may be a\nderivative work of the Library even though the source code is not.\nWhether this is true is especially significant if the work can be\nlinked without the Library, or if the work is itself a library.  The\nthreshold for this to be true is not precisely defined by law.\n\n  If such an object file uses only numerical parameters, data\nstructure layouts and accessors, and small macros and small inline\nfunctions (ten lines or less in length), then the use of the object\nfile is unrestricted, regardless of whether it is legally a derivative\nwork.  (Executables containing this object code plus portions of the\nLibrary will still fall under Section 6.)\n\n  Otherwise, if the work is a derivative of the Library, you may\ndistribute the object code for the work under the terms of Section 6.\nAny executables containing that work also fall under Section 6,\nwhether or not they are linked directly with the Library itself.\n\x0c\n  6. As an exception to the Sections above, you may also combine or\nlink a "work that uses the Library" with the Library to produce a\nwork containing portions of the Library, and distribute that work\nunder terms of your choice, provided that the terms permit\nmodification of the work for the customer\'s own use and reverse\nengineering for debugging such modifications.\n\n  You must give prominent notice with each copy of the work that the\nLibrary is used in it and that the Library and its use are covered by\nthis License.  You must supply a copy of this License.  If the work\nduring execution displays copyright notices, you must include the\ncopyright notice for the Library among them, as well as a reference\ndirecting the user to the copy of this License.  Also, you must do one\nof these things:\n\n    a) Accompany the work with the complete corresponding\n    machine-readable source code for the Library including whatever\n    changes were used in the work (which must be distributed under\n    Sections 1 and 2 above); and, if the work is an executable linked\n    with the Library, with the complete machine-readable "work that\n    uses the Library", as object code and/or source code, so that the\n    user can modify the Library and then relink to produce a modified\n    executable containing the modified Library.  (It is understood\n    that the user who changes the contents of definitions files in the\n    Library will not necessarily be able to recompile the application\n    to use the modified definitions.)\n\n    b) Use a suitable shared library mechanism for linking with the\n    Library.  A suitable mechanism is one that (1) uses at run time a\n    copy of the library already present on the user\'s computer system,\n    rather than copying library functions into the executable, and (2)\n    will operate properly with a modified version of the library, if\n    the user installs one, as long as the modified version is\n    interface-compatible with the version that the work was made with.\n\n    c) Accompany the work with a written offer, valid for at\n    least three years, to give the same user the materials\n    specified in Subsection 6a, above, for a charge no more\n    than the cost of performing this distribution.\n\n    d) If distribution of the work is made by offering access to copy\n    from a designated place, offer equivalent access to copy the above\n    specified materials from the same place.\n\n    e) Verify that the user has already received a copy of these\n    materials or that you have already sent this user a copy.\n\n  For an executable, the required form of the "work that uses the\nLibrary" must include any data and utility programs needed for\nreproducing the executable from it.  However, as a special exception,\nthe materials to be distributed need not include anything that is\nnormally distributed (in either source or binary form) with the major\ncomponents (compiler, kernel, and so on) of the operating system on\nwhich the executable runs, unless that component itself accompanies\nthe executable.\n\n  It may happen that this requirement contradicts the license\nrestrictions of other proprietary libraries that do not normally\naccompany the operating system.  Such a contradiction means you cannot\nuse both them and the Library together in an executable that you\ndistribute.\n\x0c\n  7. You may place library facilities that are a work based on the\nLibrary side-by-side in a single library together with other library\nfacilities not covered by this License, and distribute such a combined\nlibrary, provided that the separate distribution of the work based on\nthe Library and of the other library facilities is otherwise\npermitted, and provided that you do these two things:\n\n    a) Accompany the combined library with a copy of the same work\n    based on the Library, uncombined with any other library\n    facilities.  This must be distributed under the terms of the\n    Sections above.\n\n    b) Give prominent notice with the combined library of the fact\n    that part of it is a work based on the Library, and explaining\n    where to find the accompanying uncombined form of the same work.\n\n  8. You may not copy, modify, sublicense, link with, or distribute\nthe Library except as expressly provided under this License.  Any\nattempt otherwise to copy, modify, sublicense, link with, or\ndistribute the Library is void, and will automatically terminate your\nrights under this License.  However, parties who have received copies,\nor rights, from you under this License will not have their licenses\nterminated so long as such parties remain in full compliance.\n\n  9. You are not required to accept this License, since you have not\nsigned it.  However, nothing else grants you permission to modify or\ndistribute the Library or its derivative works.  These actions are\nprohibited by law if you do not accept this License.  Therefore, by\nmodifying or distributing the Library (or any work based on the\nLibrary), you indicate your acceptance of this License to do so, and\nall its terms and conditions for copying, distributing or modifying\nthe Library or works based on it.\n\n  10. Each time you redistribute the Library (or any work based on the\nLibrary), the recipient automatically receives a license from the\noriginal licensor to copy, distribute, link with or modify the Library\nsubject to these terms and conditions.  You may not impose any further\nrestrictions on the recipients\' exercise of the rights granted herein.\nYou are not responsible for enforcing compliance by third parties with\nthis License.\n\x0c\n  11. If, as a consequence of a court judgment or allegation of patent\ninfringement or for any other reason (not limited to patent issues),\nconditions are imposed on you (whether by court order, agreement or\notherwise) that contradict the conditions of this License, they do not\nexcuse you from the conditions of this License.  If you cannot\ndistribute so as to satisfy simultaneously your obligations under this\nLicense and any other pertinent obligations, then as a consequence you\nmay not distribute the Library at all.  For example, if a patent\nlicense would not permit royalty-free redistribution of the Library by\nall those who receive copies directly or indirectly through you, then\nthe only way you could satisfy both it and this License would be to\nrefrain entirely from distribution of the Library.\n\nIf any portion of this section is held invalid or unenforceable under any\nparticular circumstance, the balance of the section is intended to apply,\nand the section as a whole is intended to apply in other circumstances.\n\nIt is not the purpose of this section to induce you to infringe any\npatents or other property right claims or to contest validity of any\nsuch claims; this section has the sole purpose of protecting the\nintegrity of the free software distribution system which is\nimplemented by public license practices.  Many people have made\ngenerous contributions to the wide range of software distributed\nthrough that system in reliance on consistent application of that\nsystem; it is up to the author/donor to decide if he or she is willing\nto distribute software through any other system and a licensee cannot\nimpose that choice.\n\nThis section is intended to make thoroughly clear what is believed to\nbe a consequence of the rest of this License.\n\n  12. If the distribution and/or use of the Library is restricted in\ncertain countries either by patents or by copyrighted interfaces, the\noriginal copyright holder who places the Library under this License may add\nan explicit geographical distribution limitation excluding those countries,\nso that distribution is permitted only in or among countries not thus\nexcluded.  In such case, this License incorporates the limitation as if\nwritten in the body of this License.\n\n  13. The Free Software Foundation may publish revised and/or new\nversions of the Lesser General Public License from time to time.\nSuch new versions will be similar in spirit to the present version,\nbut may differ in detail to address new problems or concerns.\n\nEach version is given a distinguishing version number.  If the Library\nspecifies a version number of this License which applies to it and\n"any later version", you have the option of following the terms and\nconditions either of that version or of any later version published by\nthe Free Software Foundation.  If the Library does not specify a\nlicense version number, you may choose any version ever published by\nthe Free Software Foundation.\n\x0c\n  14. If you wish to incorporate parts of the Library into other free\nprograms whose distribution conditions are incompatible with these,\nwrite to the author to ask for permission.  For software which is\ncopyrighted by the Free Software Foundation, write to the Free\nSoftware Foundation; we sometimes make exceptions for this.  Our\ndecision will be guided by the two goals of preserving the free status\nof all derivatives of our free software and of promoting the sharing\nand reuse of software generally.\n\n                            NO WARRANTY\n\n  15. BECAUSE THE LIBRARY IS LICENSED FREE OF CHARGE, THERE IS NO\nWARRANTY FOR THE LIBRARY, TO THE EXTENT PERMITTED BY APPLICABLE LAW.\nEXCEPT WHEN OTHERWISE STATED IN WRITING THE COPYRIGHT HOLDERS AND/OR\nOTHER PARTIES PROVIDE THE LIBRARY "AS IS" WITHOUT WARRANTY OF ANY\nKIND, EITHER EXPRESSED OR IMPLIED, INCLUDING, BUT NOT LIMITED TO, THE\nIMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR\nPURPOSE.  THE ENTIRE RISK AS TO THE QUALITY AND PERFORMANCE OF THE\nLIBRARY IS WITH YOU.  SHOULD THE LIBRARY PROVE DEFECTIVE, YOU ASSUME\nTHE COST OF ALL NECESSARY SERVICING, REPAIR OR CORRECTION.\n\n  16. IN NO EVENT UNLESS REQUIRED BY APPLICABLE LAW OR AGREED TO IN\nWRITING WILL ANY COPYRIGHT HOLDER, OR ANY OTHER PARTY WHO MAY MODIFY\nAND/OR REDISTRIBUTE THE LIBRARY AS PERMITTED ABOVE, BE LIABLE TO YOU\nFOR DAMAGES, INCLUDING ANY GENERAL, SPECIAL, INCIDENTAL OR\nCONSEQUENTIAL DAMAGES ARISING OUT OF THE USE OR INABILITY TO USE THE\nLIBRARY (INCLUDING BUT NOT LIMITED TO LOSS OF DATA OR DATA BEING\nRENDERED INACCURATE OR LOSSES SUSTAINED BY YOU OR THIRD PARTIES OR A\nFAILURE OF THE LIBRARY TO OPERATE WITH ANY OTHER SOFTWARE), EVEN IF\nSUCH HOLDER OR OTHER PARTY HAS BEEN ADVISED OF THE POSSIBILITY OF SUCH\nDAMAGES.\n\n                     END OF TERMS AND CONDITIONS\n\x0c\n           How to Apply These Terms to Your New Libraries\n\n  If you develop a new library, and you want it to be of the greatest\npossible use to the public, we recommend making it free software that\neveryone can redistribute and change.  You can do so by permitting\nredistribution under these terms (or, alternatively, under the terms of the\nordinary General Public License).\n\n  To apply these terms, attach the following notices to the library.  It is\nsafest to attach them to the start of each source file to most effectively\nconvey the exclusion of warranty; and each file should have at least the\n"copyright" line and a pointer to where the full notice is found.\n\n    <one line to give the library\'s name and a brief idea of what it does.>\n    Copyright (C) <year>  <name of author>\n\n    This library is free software; you can redistribute it and/or\n    modify it under the terms of the GNU Lesser General Public\n    License as published by the Free Software Foundation; either\n    version 2.1 of the License, or (at your option) any later version.\n\n    This library is distributed in the hope that it will be useful,\n    but WITHOUT ANY WARRANTY; without even the implied warranty of\n    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU\n    Lesser General Public License for more details.\n\n    You should have received a copy of the GNU Lesser General Public\n    License along with this library; if not, see <https://www.gnu.org/licenses/>.\n\nAlso add information on how to contact you by electronic and paper mail.\n\nYou should also get your employer (if you work as a programmer) or your\nschool, if any, to sign a "copyright disclaimer" for the library, if\nnecessary.  Here is a sample; alter the names:\n\n  Yoyodyne, Inc., hereby disclaims all copyright interest in the\n  library `Frob\' (a library for tweaking knobs) written by James Random Hacker.\n\n  <signature of Moe Ghoul>, 1 April 1990\n  Moe Ghoul, President of Vice\n\nThat\'s all there is to it!'

GPL_2_0_TEXT = '                    GNU GENERAL PUBLIC LICENSE\n                       Version 2, June 1991\n\n Copyright (C) 1989, 1991 Free Software Foundation, Inc.,\n <https://fsf.org/>\n Everyone is permitted to copy and distribute verbatim copies\n of this license document, but changing it is not allowed.\n\n                            Preamble\n\n  The licenses for most software are designed to take away your\nfreedom to share and change it.  By contrast, the GNU General Public\nLicense is intended to guarantee your freedom to share and change free\nsoftware--to make sure the software is free for all its users.  This\nGeneral Public License applies to most of the Free Software\nFoundation\'s software and to any other program whose authors commit to\nusing it.  (Some other Free Software Foundation software is covered by\nthe GNU Lesser General Public License instead.)  You can apply it to\nyour programs, too.\n\n  When we speak of free software, we are referring to freedom, not\nprice.  Our General Public Licenses are designed to make sure that you\nhave the freedom to distribute copies of free software (and charge for\nthis service if you wish), that you receive source code or can get it\nif you want it, that you can change the software or use pieces of it\nin new free programs; and that you know you can do these things.\n\n  To protect your rights, we need to make restrictions that forbid\nanyone to deny you these rights or to ask you to surrender the rights.\nThese restrictions translate to certain responsibilities for you if you\ndistribute copies of the software, or if you modify it.\n\n  For example, if you distribute copies of such a program, whether\ngratis or for a fee, you must give the recipients all the rights that\nyou have.  You must make sure that they, too, receive or can get the\nsource code.  And you must show them these terms so they know their\nrights.\n\n  We protect your rights with two steps: (1) copyright the software, and\n(2) offer you this license which gives you legal permission to copy,\ndistribute and/or modify the software.\n\n  Also, for each author\'s protection and ours, we want to make certain\nthat everyone understands that there is no warranty for this free\nsoftware.  If the software is modified by someone else and passed on, we\nwant its recipients to know that what they have is not the original, so\nthat any problems introduced by others will not reflect on the original\nauthors\' reputations.\n\n  Finally, any free program is threatened constantly by software\npatents.  We wish to avoid the danger that redistributors of a free\nprogram will individually obtain patent licenses, in effect making the\nprogram proprietary.  To prevent this, we have made it clear that any\npatent must be licensed for everyone\'s free use or not licensed at all.\n\n  The precise terms and conditions for copying, distribution and\nmodification follow.\n\n                    GNU GENERAL PUBLIC LICENSE\n   TERMS AND CONDITIONS FOR COPYING, DISTRIBUTION AND MODIFICATION\n\n  0. This License applies to any program or other work which contains\na notice placed by the copyright holder saying it may be distributed\nunder the terms of this General Public License.  The "Program", below,\nrefers to any such program or work, and a "work based on the Program"\nmeans either the Program or any derivative work under copyright law:\nthat is to say, a work containing the Program or a portion of it,\neither verbatim or with modifications and/or translated into another\nlanguage.  (Hereinafter, translation is included without limitation in\nthe term "modification".)  Each licensee is addressed as "you".\n\nActivities other than copying, distribution and modification are not\ncovered by this License; they are outside its scope.  The act of\nrunning the Program is not restricted, and the output from the Program\nis covered only if its contents constitute a work based on the\nProgram (independent of having been made by running the Program).\nWhether that is true depends on what the Program does.\n\n  1. You may copy and distribute verbatim copies of the Program\'s\nsource code as you receive it, in any medium, provided that you\nconspicuously and appropriately publish on each copy an appropriate\ncopyright notice and disclaimer of warranty; keep intact all the\nnotices that refer to this License and to the absence of any warranty;\nand give any other recipients of the Program a copy of this License\nalong with the Program.\n\nYou may charge a fee for the physical act of transferring a copy, and\nyou may at your option offer warranty protection in exchange for a fee.\n\n  2. You may modify your copy or copies of the Program or any portion\nof it, thus forming a work based on the Program, and copy and\ndistribute such modifications or work under the terms of Section 1\nabove, provided that you also meet all of these conditions:\n\n    a) You must cause the modified files to carry prominent notices\n    stating that you changed the files and the date of any change.\n\n    b) You must cause any work that you distribute or publish, that in\n    whole or in part contains or is derived from the Program or any\n    part thereof, to be licensed as a whole at no charge to all third\n    parties under the terms of this License.\n\n    c) If the modified program normally reads commands interactively\n    when run, you must cause it, when started running for such\n    interactive use in the most ordinary way, to print or display an\n    announcement including an appropriate copyright notice and a\n    notice that there is no warranty (or else, saying that you provide\n    a warranty) and that users may redistribute the program under\n    these conditions, and telling the user how to view a copy of this\n    License.  (Exception: if the Program itself is interactive but\n    does not normally print such an announcement, your work based on\n    the Program is not required to print an announcement.)\n\nThese requirements apply to the modified work as a whole.  If\nidentifiable sections of that work are not derived from the Program,\nand can be reasonably considered independent and separate works in\nthemselves, then this License, and its terms, do not apply to those\nsections when you distribute them as separate works.  But when you\ndistribute the same sections as part of a whole which is a work based\non the Program, the distribution of the whole must be on the terms of\nthis License, whose permissions for other licensees extend to the\nentire whole, and thus to each and every part regardless of who wrote it.\n\nThus, it is not the intent of this section to claim rights or contest\nyour rights to work written entirely by you; rather, the intent is to\nexercise the right to control the distribution of derivative or\ncollective works based on the Program.\n\nIn addition, mere aggregation of another work not based on the Program\nwith the Program (or with a work based on the Program) on a volume of\na storage or distribution medium does not bring the other work under\nthe scope of this License.\n\n  3. You may copy and distribute the Program (or a work based on it,\nunder Section 2) in object code or executable form under the terms of\nSections 1 and 2 above provided that you also do one of the following:\n\n    a) Accompany it with the complete corresponding machine-readable\n    source code, which must be distributed under the terms of Sections\n    1 and 2 above on a medium customarily used for software interchange; or,\n\n    b) Accompany it with a written offer, valid for at least three\n    years, to give any third party, for a charge no more than your\n    cost of physically performing source distribution, a complete\n    machine-readable copy of the corresponding source code, to be\n    distributed under the terms of Sections 1 and 2 above on a medium\n    customarily used for software interchange; or,\n\n    c) Accompany it with the information you received as to the offer\n    to distribute corresponding source code.  (This alternative is\n    allowed only for noncommercial distribution and only if you\n    received the program in object code or executable form with such\n    an offer, in accord with Subsection b above.)\n\nThe source code for a work means the preferred form of the work for\nmaking modifications to it.  For an executable work, complete source\ncode means all the source code for all modules it contains, plus any\nassociated interface definition files, plus the scripts used to\ncontrol compilation and installation of the executable.  However, as a\nspecial exception, the source code distributed need not include\nanything that is normally distributed (in either source or binary\nform) with the major components (compiler, kernel, and so on) of the\noperating system on which the executable runs, unless that component\nitself accompanies the executable.\n\nIf distribution of executable or object code is made by offering\naccess to copy from a designated place, then offering equivalent\naccess to copy the source code from the same place counts as\ndistribution of the source code, even though third parties are not\ncompelled to copy the source along with the object code.\n\n  4. You may not copy, modify, sublicense, or distribute the Program\nexcept as expressly provided under this License.  Any attempt\notherwise to copy, modify, sublicense or distribute the Program is\nvoid, and will automatically terminate your rights under this License.\nHowever, parties who have received copies, or rights, from you under\nthis License will not have their licenses terminated so long as such\nparties remain in full compliance.\n\n  5. You are not required to accept this License, since you have not\nsigned it.  However, nothing else grants you permission to modify or\ndistribute the Program or its derivative works.  These actions are\nprohibited by law if you do not accept this License.  Therefore, by\nmodifying or distributing the Program (or any work based on the\nProgram), you indicate your acceptance of this License to do so, and\nall its terms and conditions for copying, distributing or modifying\nthe Program or works based on it.\n\n  6. Each time you redistribute the Program (or any work based on the\nProgram), the recipient automatically receives a license from the\noriginal licensor to copy, distribute or modify the Program subject to\nthese terms and conditions.  You may not impose any further\nrestrictions on the recipients\' exercise of the rights granted herein.\nYou are not responsible for enforcing compliance by third parties to\nthis License.\n\n  7. If, as a consequence of a court judgment or allegation of patent\ninfringement or for any other reason (not limited to patent issues),\nconditions are imposed on you (whether by court order, agreement or\notherwise) that contradict the conditions of this License, they do not\nexcuse you from the conditions of this License.  If you cannot\ndistribute so as to satisfy simultaneously your obligations under this\nLicense and any other pertinent obligations, then as a consequence you\nmay not distribute the Program at all.  For example, if a patent\nlicense would not permit royalty-free redistribution of the Program by\nall those who receive copies directly or indirectly through you, then\nthe only way you could satisfy both it and this License would be to\nrefrain entirely from distribution of the Program.\n\nIf any portion of this section is held invalid or unenforceable under\nany particular circumstance, the balance of the section is intended to\napply and the section as a whole is intended to apply in other\ncircumstances.\n\nIt is not the purpose of this section to induce you to infringe any\npatents or other property right claims or to contest validity of any\nsuch claims; this section has the sole purpose of protecting the\nintegrity of the free software distribution system, which is\nimplemented by public license practices.  Many people have made\ngenerous contributions to the wide range of software distributed\nthrough that system in reliance on consistent application of that\nsystem; it is up to the author/donor to decide if he or she is willing\nto distribute software through any other system and a licensee cannot\nimpose that choice.\n\nThis section is intended to make thoroughly clear what is believed to\nbe a consequence of the rest of this License.\n\n  8. If the distribution and/or use of the Program is restricted in\ncertain countries either by patents or by copyrighted interfaces, the\noriginal copyright holder who places the Program under this License\nmay add an explicit geographical distribution limitation excluding\nthose countries, so that distribution is permitted only in or among\ncountries not thus excluded.  In such case, this License incorporates\nthe limitation as if written in the body of this License.\n\n  9. The Free Software Foundation may publish revised and/or new versions\nof the General Public License from time to time.  Such new versions will\nbe similar in spirit to the present version, but may differ in detail to\naddress new problems or concerns.\n\nEach version is given a distinguishing version number.  If the Program\nspecifies a version number of this License which applies to it and "any\nlater version", you have the option of following the terms and conditions\neither of that version or of any later version published by the Free\nSoftware Foundation.  If the Program does not specify a version number of\nthis License, you may choose any version ever published by the Free Software\nFoundation.\n\n  10. If you wish to incorporate parts of the Program into other free\nprograms whose distribution conditions are different, write to the author\nto ask for permission.  For software which is copyrighted by the Free\nSoftware Foundation, write to the Free Software Foundation; we sometimes\nmake exceptions for this.  Our decision will be guided by the two goals\nof preserving the free status of all derivatives of our free software and\nof promoting the sharing and reuse of software generally.\n\n                            NO WARRANTY\n\n  11. BECAUSE THE PROGRAM IS LICENSED FREE OF CHARGE, THERE IS NO WARRANTY\nFOR THE PROGRAM, TO THE EXTENT PERMITTED BY APPLICABLE LAW.  EXCEPT WHEN\nOTHERWISE STATED IN WRITING THE COPYRIGHT HOLDERS AND/OR OTHER PARTIES\nPROVIDE THE PROGRAM "AS IS" WITHOUT WARRANTY OF ANY KIND, EITHER EXPRESSED\nOR IMPLIED, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF\nMERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE.  THE ENTIRE RISK AS\nTO THE QUALITY AND PERFORMANCE OF THE PROGRAM IS WITH YOU.  SHOULD THE\nPROGRAM PROVE DEFECTIVE, YOU ASSUME THE COST OF ALL NECESSARY SERVICING,\nREPAIR OR CORRECTION.\n\n  12. IN NO EVENT UNLESS REQUIRED BY APPLICABLE LAW OR AGREED TO IN WRITING\nWILL ANY COPYRIGHT HOLDER, OR ANY OTHER PARTY WHO MAY MODIFY AND/OR\nREDISTRIBUTE THE PROGRAM AS PERMITTED ABOVE, BE LIABLE TO YOU FOR DAMAGES,\nINCLUDING ANY GENERAL, SPECIAL, INCIDENTAL OR CONSEQUENTIAL DAMAGES ARISING\nOUT OF THE USE OR INABILITY TO USE THE PROGRAM (INCLUDING BUT NOT LIMITED\nTO LOSS OF DATA OR DATA BEING RENDERED INACCURATE OR LOSSES SUSTAINED BY\nYOU OR THIRD PARTIES OR A FAILURE OF THE PROGRAM TO OPERATE WITH ANY OTHER\nPROGRAMS), EVEN IF SUCH HOLDER OR OTHER PARTY HAS BEEN ADVISED OF THE\nPOSSIBILITY OF SUCH DAMAGES.\n\n                     END OF TERMS AND CONDITIONS\n\n            How to Apply These Terms to Your New Programs\n\n  If you develop a new program, and you want it to be of the greatest\npossible use to the public, the best way to achieve this is to make it\nfree software which everyone can redistribute and change under these terms.\n\n  To do so, attach the following notices to the program.  It is safest\nto attach them to the start of each source file to most effectively\nconvey the exclusion of warranty; and each file should have at least\nthe "copyright" line and a pointer to where the full notice is found.\n\n    <one line to give the program\'s name and a brief idea of what it does.>\n    Copyright (C) <year>  <name of author>\n\n    This program is free software; you can redistribute it and/or modify\n    it under the terms of the GNU General Public License as published by\n    the Free Software Foundation; either version 2 of the License, or\n    (at your option) any later version.\n\n    This program is distributed in the hope that it will be useful,\n    but WITHOUT ANY WARRANTY; without even the implied warranty of\n    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the\n    GNU General Public License for more details.\n\n    You should have received a copy of the GNU General Public License along\n    with this program; if not, see <https://www.gnu.org/licenses/>.\n\nAlso add information on how to contact you by electronic and paper mail.\n\nIf the program is interactive, make it output a short notice like this\nwhen it starts in an interactive mode:\n\n    Gnomovision version 69, Copyright (C) year name of author\n    Gnomovision comes with ABSOLUTELY NO WARRANTY; for details type `show w\'.\n    This is free software, and you are welcome to redistribute it\n    under certain conditions; type `show c\' for details.\n\nThe hypothetical commands `show w\' and `show c\' should show the appropriate\nparts of the General Public License.  Of course, the commands you use may\nbe called something other than `show w\' and `show c\'; they could even be\nmouse-clicks or menu items--whatever suits your program.\n\nYou should also get your employer (if you work as a programmer) or your\nschool, if any, to sign a "copyright disclaimer" for the program, if\nnecessary.  Here is a sample; alter the names:\n\n  Yoyodyne, Inc., hereby disclaims all copyright interest in the program\n  `Gnomovision\' (which makes passes at compilers) written by James Hacker.\n\n  <signature of Moe Ghoul>, 1 April 1989\n  Moe Ghoul, President of Vice\n\nThis General Public License does not permit incorporating your program into\nproprietary programs.  If your program is a subroutine library, you may\nconsider it more useful to permit linking proprietary applications with the\nlibrary.  If this is what you want to do, use the GNU Lesser General\nPublic License instead of this License.'

CC0_1_0_TEXT = 'Creative Commons Legal Code\n\nCC0 1.0 Universal\n\n    CREATIVE COMMONS CORPORATION IS NOT A LAW FIRM AND DOES NOT PROVIDE\n    LEGAL SERVICES. DISTRIBUTION OF THIS DOCUMENT DOES NOT CREATE AN\n    ATTORNEY-CLIENT RELATIONSHIP. CREATIVE COMMONS PROVIDES THIS\n    INFORMATION ON AN "AS-IS" BASIS. CREATIVE COMMONS MAKES NO WARRANTIES\n    REGARDING THE USE OF THIS DOCUMENT OR THE INFORMATION OR WORKS\n    PROVIDED HEREUNDER, AND DISCLAIMS LIABILITY FOR DAMAGES RESULTING FROM\n    THE USE OF THIS DOCUMENT OR THE INFORMATION OR WORKS PROVIDED\n    HEREUNDER.\n\nStatement of Purpose\n\nThe laws of most jurisdictions throughout the world automatically confer\nexclusive Copyright and Related Rights (defined below) upon the creator\nand subsequent owner(s) (each and all, an "owner") of an original work of\nauthorship and/or a database (each, a "Work").\n\nCertain owners wish to permanently relinquish those rights to a Work for\nthe purpose of contributing to a commons of creative, cultural and\nscientific works ("Commons") that the public can reliably and without fear\nof later claims of infringement build upon, modify, incorporate in other\nworks, reuse and redistribute as freely as possible in any form whatsoever\nand for any purposes, including without limitation commercial purposes.\nThese owners may contribute to the Commons to promote the ideal of a free\nculture and the further production of creative, cultural and scientific\nworks, or to gain reputation or greater distribution for their Work in\npart through the use and efforts of others.\n\nFor these and/or other purposes and motivations, and without any\nexpectation of additional consideration or compensation, the person\nassociating CC0 with a Work (the "Affirmer"), to the extent that he or she\nis an owner of Copyright and Related Rights in the Work, voluntarily\nelects to apply CC0 to the Work and publicly distribute the Work under its\nterms, with knowledge of his or her Copyright and Related Rights in the\nWork and the meaning and intended legal effect of CC0 on those rights.\n\n1. Copyright and Related Rights. A Work made available under CC0 may be\nprotected by copyright and related or neighboring rights ("Copyright and\nRelated Rights"). Copyright and Related Rights include, but are not\nlimited to, the following:\n\n  i. the right to reproduce, adapt, distribute, perform, display,\n     communicate, and translate a Work;\n ii. moral rights retained by the original author(s) and/or performer(s);\niii. publicity and privacy rights pertaining to a person\'s image or\n     likeness depicted in a Work;\n iv. rights protecting against unfair competition in regards to a Work,\n     subject to the limitations in paragraph 4(a), below;\n  v. rights protecting the extraction, dissemination, use and reuse of data\n     in a Work;\n vi. database rights (such as those arising under Directive 96/9/EC of the\n     European Parliament and of the Council of 11 March 1996 on the legal\n     protection of databases, and under any national implementation\n     thereof, including any amended or successor version of such\n     directive); and\nvii. other similar, equivalent or corresponding rights throughout the\n     world based on applicable law or treaty, and any national\n     implementations thereof.\n\n2. Waiver. To the greatest extent permitted by, but not in contravention\nof, applicable law, Affirmer hereby overtly, fully, permanently,\nirrevocably and unconditionally waives, abandons, and surrenders all of\nAffirmer\'s Copyright and Related Rights and associated claims and causes\nof action, whether now known or unknown (including existing as well as\nfuture claims and causes of action), in the Work (i) in all territories\nworldwide, (ii) for the maximum duration provided by applicable law or\ntreaty (including future time extensions), (iii) in any current or future\nmedium and for any number of copies, and (iv) for any purpose whatsoever,\nincluding without limitation commercial, advertising or promotional\npurposes (the "Waiver"). Affirmer makes the Waiver for the benefit of each\nmember of the public at large and to the detriment of Affirmer\'s heirs and\nsuccessors, fully intending that such Waiver shall not be subject to\nrevocation, rescission, cancellation, termination, or any other legal or\nequitable action to disrupt the quiet enjoyment of the Work by the public\nas contemplated by Affirmer\'s express Statement of Purpose.\n\n3. Public License Fallback. Should any part of the Waiver for any reason\nbe judged legally invalid or ineffective under applicable law, then the\nWaiver shall be preserved to the maximum extent permitted taking into\naccount Affirmer\'s express Statement of Purpose. In addition, to the\nextent the Waiver is so judged Affirmer hereby grants to each affected\nperson a royalty-free, non transferable, non sublicensable, non exclusive,\nirrevocable and unconditional license to exercise Affirmer\'s Copyright and\nRelated Rights in the Work (i) in all territories worldwide, (ii) for the\nmaximum duration provided by applicable law or treaty (including future\ntime extensions), (iii) in any current or future medium and for any number\nof copies, and (iv) for any purpose whatsoever, including without\nlimitation commercial, advertising or promotional purposes (the\n"License"). The License shall be deemed effective as of the date CC0 was\napplied by Affirmer to the Work. Should any part of the License for any\nreason be judged legally invalid or ineffective under applicable law, such\npartial invalidity or ineffectiveness shall not invalidate the remainder\nof the License, and in such case Affirmer hereby affirms that he or she\nwill not (i) exercise any of his or her remaining Copyright and Related\nRights in the Work or (ii) assert any associated claims and causes of\naction with respect to the Work, in either case contrary to Affirmer\'s\nexpress Statement of Purpose.\n\n4. Limitations and Disclaimers.\n\n a. No trademark or patent rights held by Affirmer are waived, abandoned,\n    surrendered, licensed or otherwise affected by this document.\n b. Affirmer offers the Work as-is and makes no representations or\n    warranties of any kind concerning the Work, express, implied,\n    statutory or otherwise, including without limitation warranties of\n    title, merchantability, fitness for a particular purpose, non\n    infringement, or the absence of latent or other defects, accuracy, or\n    the present or absence of errors, whether or not discoverable, all to\n    the greatest extent permissible under applicable law.\n c. Affirmer disclaims responsibility for clearing rights of other persons\n    that may apply to the Work or any use thereof, including without\n    limitation any person\'s Copyright and Related Rights in the Work.\n    Further, Affirmer disclaims responsibility for obtaining any necessary\n    consents, permissions or other rights required for any use of the\n    Work.\n d. Affirmer understands and acknowledges that Creative Commons is not a\n    party to this document and has no duty or obligation with respect to\n    this CC0 or use of the Work.'

USB_IR_TOY_NOTICE_TEXT = (
    "USB IR Toy Firmware (https://github.com/DangerousPrototypes/USB_IR_Toy)\n"
    "Copyright Ian Lesnet 2010 (http://dangerousprototypes.com)\n"
    "License: Creative Commons Attribution-ShareAlike 3.0 Unported (CC-BY-SA-3.0)\n\n"
    + CC_BY_SA_3_0_TEXT
)

PYIRTOY_NOTICE_TEXT = (
    "PyIrToy (https://github.com/crleblanc/PyIrToy)\n"
    "Copyright (c) 2012 Chris LeBlanc\n"
    "License: Creative Commons Attribution-ShareAlike 3.0 Unported (CC-BY-SA-3.0)\n\n"
    + CC_BY_SA_3_0_TEXT
)

# Metadata overrides for artifacts whose Maven POM omits <name> or <licenses>,
# or shares an identical generic name across distinct modules.
ARTIFACT_OVERRIDES: dict[tuple[str, str], dict[str, str]] = {
    ("androidx.arch.core", "core-common"): {"name": "Android Arch-Common"},
    ("androidx.arch.core", "core-runtime"): {"name": "Android Arch-Runtime"},
    ("androidx.autofill", "autofill"): {"name": "AndroidX Autofill"},
    ("androidx.compose.material", "material-icons-core-android"): {"name": "Compose Material Icons Core"},
    ("androidx.compose.material", "material-icons-extended-android"): {"name": "Compose Material Icons Extended"},
    ("androidx.concurrent", "concurrent-futures"): {"name": "AndroidX Futures"},
    ("androidx.concurrent", "concurrent-futures-ktx"): {"name": "AndroidX Futures Kotlin Extensions"},
    ("androidx.core", "core-remoteviews"): {"name": "RemoteViews"},
    ("androidx.core", "core-viewtree"): {"name": "androidx.core:core-viewtree"},
    ("androidx.customview", "customview-poolingcontainer"): {"name": "androidx.customview:poolingcontainer"},
    ("androidx.datastore", "datastore"): {"name": "Android DataStore"},
    ("androidx.datastore", "datastore-core"): {"name": "Android DataStore Core"},
    ("androidx.datastore", "datastore-preferences"): {"name": "Android Preferences DataStore"},
    ("androidx.datastore", "datastore-preferences-core"): {"name": "Android Preferences DataStore Core"},
    ("androidx.interpolator", "interpolator"): {"name": "Android Support Library Interpolators"},
    ("androidx.profileinstaller", "profileinstaller"): {"name": "Profile Installer"},
    ("androidx.startup", "startup-runtime"): {"name": "Android App Startup Runtime"},
    ("androidx.tracing", "tracing"): {"name": "Android Tracing"},
    ("androidx.versionedparcelable", "versionedparcelable"): {"name": "VersionedParcelable"},
    ("co.touchlab", "stately-concurrency-jvm"): {"name": "Stately Concurrency"},
    ("co.touchlab", "stately-concurrent-collections-jvm"): {"name": "Stately Concurrent Collections"},
    ("co.touchlab", "stately-strict-jvm"): {"name": "Stately Strict"},
    ("com.github.mik3y", "usb-serial-for-android"): {
        "name": "usb-serial-for-android",
        "license": "MIT",
        "licenseUrl": USB_SERIAL_MIT_URL,
        "document": "mit_usb_serial",
    },
    ("com.google.guava", "listenablefuture"): {"name": "Guava ListenableFuture only"},
    ("org.jetbrains", "annotations"): {
        "name": "JetBrains Java Annotations",
        "licenseUrl": APACHE_2_0_HTTPS_URL,
    },
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-android"): {
        "name": "kotlinx-coroutines-android",
        "licenseUrl": APACHE_2_0_HTTPS_URL,
    },
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm"): {
        "name": "kotlinx-coroutines-core",
        "licenseUrl": APACHE_2_0_HTTPS_URL,
    },
    ("org.jetbrains.kotlinx", "kotlinx-serialization-core-jvm"): {
        "name": "kotlinx-serialization-core",
        "licenseUrl": APACHE_2_0_HTTPS_URL,
    },
    ("org.jetbrains.kotlinx", "kotlinx-serialization-json-jvm"): {
        "name": "kotlinx-serialization-json",
        "licenseUrl": APACHE_2_0_HTTPS_URL,
    },
    ("org.jspecify", "jspecify"): {"name": "JSpecify annotations"},
}

PROJECT_LICENSE_ENTRY: dict = {
    "id": PROJECT_LICENSE_ID,
    "name": "Rimoat",
    "version": "main",
    "license": PROJECT_SPDX_LICENSE,
    "licenseUrl": GPL_3_0_URL,
    "debugOnly": False,
    "document_keys": ("gpl_3_0",),
}

# Open-source protocol references cited in docs/USB_IR_PROTOCOLS.md
# (usb-serial-for-android is already covered as a packaged runtime Maven artifact).
PROTOCOL_REFERENCE_ENTRIES: tuple[dict, ...] = (
    {
        "id": "reference:mcauser/micropython-ys-irtm",
        "name": "micropython-ys-irtm",
        "version": "master",
        "license": "MIT",
        "licenseUrl": YS_IRTM_MIT_URL,
        "debugOnly": False,
        "document_key": "mit_ys_irtm",
    },
    {
        "id": "reference:DangerousPrototypes/USB_IR_Toy",
        "name": "USB IR Toy Firmware",
        "version": "1.0",
        "license": "CC-BY-SA-3.0",
        "licenseUrl": CC_BY_SA_3_0_URL,
        "debugOnly": False,
        "document_key": "cc_by_sa_usb_ir_toy",
    },
    {
        "id": "reference:crleblanc/PyIrToy",
        "name": "PyIrToy",
        "version": "0.2.6",
        "license": "CC-BY-SA-3.0",
        "licenseUrl": CC_BY_SA_3_0_URL,
        "debugOnly": False,
        "document_key": "cc_by_sa_pyirtoy",
    },
)

# Additional upstream encoder / public IR catalog attributions registered by feature modules.
# Entries may set "license" to any key in STANDARD_LICENSE_SPECS (e.g. "LGPL-2.1-or-later",
# "GPL-3.0-or-later", "CC0-1.0") and optionally provide "notice_header" to prepend upstream
# copyright lines ahead of the verified full standard license text.
UPSTREAM_ATTRIBUTION_ENTRIES: tuple[dict, ...] = (
    {
        "id": "reference:crankyoldgit/IRremoteESP8266",
        "name": "IRremoteESP8266",
        "version": "2.9.0",
        "license": "LGPL-2.1-only",
        "licenseUrl": "https://github.com/crankyoldgit/IRremoteESP8266/blob/v2.9.0/LICENSE.txt",
        "debugOnly": False,
        "notice_header": (
            "IRremoteESP8266 Air-Conditioner Protocol Bitfield & Checksum Specifications (v2.9.0)\n"
            "Copyright (c) 2015-2024 David Conran (crankyoldgit), Sebastien Warin, Mark Szabo,\n"
            "Ken Shirriff, and IRremoteESP8266 contributors.\n"
            "Source: https://github.com/crankyoldgit/IRremoteESP8266\n"
            "Licensed under the GNU Lesser General Public License v2.1 only (LGPL-2.1-only).\n"
            "Relicensed for compatibility with Rimoat (GPL-3.0-or-later) under LGPL-2.1 Section 3,\n"
            "which permits opting to apply the ordinary GNU General Public License v2 or a newer version (GPLv3).\n"
            "Includes Ken Shirriff's original IRremote notice preserved in src/IRremoteESP8266.h."
        ),
    },
    {
        "id": "catalog:Lucaslhm/Flipper-IRDB",
        "name": "Flipper-IRDB",
        "version": "677dcea (post-2319685)",
        "license": "CC0-1.0",
        "licenseUrl": "https://github.com/Lucaslhm/Flipper-IRDB/blob/677dcea60a8bcfb4071062bbb6bf518768505628/LICENSE",
        "debugOnly": False,
        "notice_header": (
            "Flipper-IRDB Community Infrared Signal Database (post-2319685 CC0-1.0 additions)\n"
            "Source: https://github.com/Lucaslhm/Flipper-IRDB\n"
            "Snapshot commit: 677dcea60a8bcfb4071062bbb6bf518768505628 (strictly commits after\n"
            "2319685f2cbf0cd3f809609622cade14d24fb819, excluding _Converted_/ third-party dumps).\n"
            "Dedicated to the public domain under Creative Commons Zero v1.0 Universal (CC0-1.0)."
        ),
    },
    {
        "id": "catalog:lirc/lirc-remotes",
        "name": "LIRC Remotes Database",
        "version": "291b40f",
        "license": "GPL-2.0-or-later",
        "licenseUrl": "https://sourceforge.net/p/lirc-remotes/code/ci/291b40f436a4a17cc72b24c8eb411f6213ee88e5/tree/",
        "debugOnly": False,
        "notice_header": (
            "LIRC Official Infrared Remote Control Configuration Database (lirc-remotes)\n"
            "Copyright (c) 1998-2024 Christoph Bartelmus, Alec Leamas, and LIRC contributors.\n"
            "Source: https://git.code.sf.net/p/lirc-remotes/code (commit 291b40f436a4a17cc72b24c8eb411f6213ee88e5)\n"
            "Licensed under the GNU General Public License v2.0 or (at your option) any later version."
        ),
    },
    {
        "id": "catalog:smartHomeHub/SmartIR",
        "name": "SmartIR",
        "version": "3dca407",
        "license": "MIT",
        "licenseUrl": SMARTIR_MIT_URL,
        "debugOnly": False,
        "document_key": "mit_smartir",
    },
    {
        "id": "catalog:litinoveweedle/SmartIR",
        "name": "SmartIR (litinoveweedle)",
        "version": "cbccf9c",
        "license": "MIT",
        "licenseUrl": SMARTIR_LITINOVEWEEDLE_MIT_URL,
        "debugOnly": False,
        "document_key": "mit_smartir_litinoveweedle",
    },
    {
        "id": "catalog:bengtmartensson/GirrLib",
        "name": "GirrLib",
        "version": "9c1ddcf",
        "license": "CC0-1.0",
        "licenseUrl": "https://github.com/bengtmartensson/GirrLib/blob/9c1ddcf3a51eae75f4891dafecce0c606a961e2e/LICENSE",
        "debugOnly": False,
        "notice_header": (
            "GirrLib Infrared Remote Control Definitions (Girr XML format)\n"
            "Author: Bengt Martensson and contributors\n"
            "Source: https://github.com/bengtmartensson/GirrLib (commit 9c1ddcf3a51eae75f4891dafecce0c606a961e2e)\n"
            "Dedicated to the public domain under Creative Commons Zero v1.0 Universal (CC0-1.0)."
        ),
    },
)

DOCUMENT_TEXTS: dict[str, str] = {
    "apache_2_0": APACHE_2_0_TEXT,
    "bsd_3_protobuf": BSD_3_PROTOBUF_TEXT,
    "mit_usb_serial": MIT_USB_SERIAL_TEXT,
    "mit_ys_irtm": MIT_YS_IRTM_TEXT,
    "mit_smartir": MIT_SMARTIR_TEXT,
    "mit_smartir_litinoveweedle": MIT_SMARTIR_LITINOVEWEEDLE_TEXT,
    "cc_by_sa_3_0": CC_BY_SA_3_0_TEXT,
    "cc_by_sa_usb_ir_toy": USB_IR_TOY_NOTICE_TEXT,
    "cc_by_sa_pyirtoy": PYIRTOY_NOTICE_TEXT,
    "gpl_3_0": GPL_3_0_TEXT,
    "lgpl_3_0": LGPL_3_0_TEXT,
    "lgpl_2_1": LGPL_2_1_TEXT,
    "gpl_2_0": GPL_2_0_TEXT,
    "cc0_1_0": CC0_1_0_TEXT,
}

EXPECTED_DOCUMENT_SHA256: dict[str, str] = {
    "apache_2_0": "283ea6cc2997a1a70da0049e09adf9317bb60ca1b51279b65196b83a69e1996b",
    "bsd_3_protobuf": "95bc0839fe9ffb3baf1b5ad8f5c347b58a07196387b3939c9f121d48461443dc",
    "mit_usb_serial": "43212dfa541d5ae1d88f11055ef9a7ffa7715bf260af80bed0c969330aae27cf",
    "mit_ys_irtm": "3e2f198bb22eae9d323c855278dee1b76fae4540bd3ae3f5c1c5f2cb4315f45f",
    "mit_smartir": "be0daf51f0ce342c392af970643c5a5ed5ef3d7bf97ca2c4ee0777e6aec39865",
    "mit_smartir_litinoveweedle": "a45491e04a8c2bf3073d6f660dc2cd585f33f54b8a6cce92457fddedc1238de3",
    "cc_by_sa_3_0": "075dad5e5fc96c27014fabc269f4f5732909cffd178a486f546d982b6cf86b74",
    "cc_by_sa_usb_ir_toy": "eb8f285607d2c5294a606bfb6b89ce2e133962be0d4f9daaedc791443bb6178e",
    "cc_by_sa_pyirtoy": "1f07d0d68fdfffd318fb3a051c80ced1e959ffb860c8161f7f2042c086c15b1e",
    "gpl_3_0": "8b1ba204bb69a0ade2bfcf65ef294a920f6bb361b317dba43c7ef29d96332b9b",
    "lgpl_3_0": "a5681bf9b05db14d86776930017c647ad9e6e56ff6bbcfdf21e5848288dfaf1b",
    "lgpl_2_1": "dcbea5e0d91fbe14fbdfcba9a478013d346a1bb8fb0007df87bfe0f14ef09b88",
    "gpl_2_0": "de124e5a899ae4074ebf5c0f790494178ab66d310606b86203d67a6f3ef45168",
    "cc0_1_0": "6d489af6292662d9e36d34ce49423784984a5f6e41d7b58f49b01264df59fa03",
}

STANDARD_LICENSE_SPECS: dict[str, dict] = {
    "Apache-2.0": {
        "spdx": "Apache-2.0",
        "url": APACHE_2_0_HTTPS_URL,
        "document_keys": ("apache_2_0",),
        "required_text_key": "apache_2_0",
    },
    "GPL-3.0": {
        "spdx": "GPL-3.0-or-later",
        "url": GPL_3_0_URL,
        "document_keys": ("gpl_3_0",),
        "required_text_key": "gpl_3_0",
    },
    "GPL-3.0-or-later": {
        "spdx": "GPL-3.0-or-later",
        "url": GPL_3_0_URL,
        "document_keys": ("gpl_3_0",),
        "required_text_key": "gpl_3_0",
    },
    "GPL-3.0-only": {
        "spdx": "GPL-3.0-only",
        "url": GPL_3_0_URL,
        "document_keys": ("gpl_3_0",),
        "required_text_key": "gpl_3_0",
    },
    "LGPL-2.1-only": {
        "spdx": "LGPL-2.1-only",
        "url": LGPL_2_1_URL,
        "document_keys": ("lgpl_2_1",),
        "required_text_key": "lgpl_2_1",
    },
    "LGPL-2.1-or-later": {
        "spdx": "LGPL-2.1-or-later",
        "url": LGPL_2_1_URL,
        "document_keys": ("lgpl_2_1",),
        "required_text_key": "lgpl_2_1",
    },
    "LGPL-3.0": {
        "spdx": "LGPL-3.0-or-later",
        "url": LGPL_3_0_URL,
        "document_keys": ("lgpl_3_0", "gpl_3_0"),
        "required_text_key": "lgpl_3_0",
    },
    "LGPL-3.0-or-later": {
        "spdx": "LGPL-3.0-or-later",
        "url": LGPL_3_0_URL,
        "document_keys": ("lgpl_3_0", "gpl_3_0"),
        "required_text_key": "lgpl_3_0",
    },
    "LGPL-3.0-only": {
        "spdx": "LGPL-3.0-only",
        "url": LGPL_3_0_URL,
        "document_keys": ("lgpl_3_0", "gpl_3_0"),
        "required_text_key": "lgpl_3_0",
    },
    "GPL-2.0-or-later": {
        "spdx": "GPL-2.0-or-later",
        "url": GPL_2_0_URL,
        "document_keys": ("gpl_2_0",),
        "required_text_key": "gpl_2_0",
    },
    "CC0-1.0": {
        "spdx": "CC0-1.0",
        "url": CC0_1_0_URL,
        "document_keys": ("cc0_1_0",),
        "required_text_key": "cc0_1_0",
    },
    "CC-BY-SA-3.0": {
        "spdx": "CC-BY-SA-3.0",
        "url": CC_BY_SA_3_0_URL,
        "document_keys": ("cc_by_sa_3_0",),
        "required_text_key": "cc_by_sa_3_0",
    },
}

TEXT_SOURCES: dict[str, str] = {
    "Apache-2.0": APACHE_2_0_HTTPS_URL,
    "BSD-3-Clause": "https://raw.githubusercontent.com/protocolbuffers/protobuf/v3.21.12/LICENSE",
    "MIT (usb-serial-for-android)": USB_SERIAL_MIT_URL,
    "MIT (micropython-ys-irtm)": YS_IRTM_MIT_URL,
    "MIT (SmartIR)": SMARTIR_MIT_URL,
    "MIT (SmartIR litinoveweedle)": SMARTIR_LITINOVEWEEDLE_MIT_URL,
    "CC-BY-SA-3.0": CC_BY_SA_3_0_URL,
    "CC0-1.0": CC0_1_0_URL,
    "GPL-2.0-or-later": GPL_2_0_URL,
    "GPL-3.0-only": GPL_3_0_URL,
    "GPL-3.0-or-later": GPL_3_0_URL,
    "LGPL-2.1-only": LGPL_2_1_URL,
    "LGPL-2.1-or-later": LGPL_2_1_URL,
    "LGPL-3.0-only": LGPL_3_0_URL,
    "LGPL-3.0-or-later": LGPL_3_0_URL,
}

OBSOLETE_ARTIFACTS: tuple[str, ...] = (
    "androidx.compose.material:material-android:",
)

GRADLE_EXPORT_INIT = """
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import groovy.json.JsonOutput

allprojects { proj ->
    if (proj.path == ':app') {
        proj.afterEvaluate {
            proj.tasks.register('exportRuntimeLicenseArtifacts') {
                doLast {
                    def outPath = proj.findProperty('licenseArtifactsOut')
                    def extract = { String cfgName ->
                        def cfg = proj.configurations.getByName(cfgName)
                        def seen = new LinkedHashMap()
                        cfg.incoming.artifactView { view ->
                            view.componentFilter { cid -> cid instanceof ModuleComponentIdentifier }
                        }.artifacts.artifacts.each { art ->
                            def id = art.id.componentIdentifier
                            if (id instanceof ModuleComponentIdentifier) {
                                def key = id.group + ':' + id.module + ':' + id.version
                                if (!seen.containsKey(key)) {
                                    seen.put(key, [
                                        group: id.group,
                                        module: id.module,
                                        version: id.version,
                                        file: art.file.name,
                                    ])
                                }
                            }
                        }
                        return seen.values().toList()
                    }
                    def payload = [
                        release: extract('releaseRuntimeClasspath'),
                        debug: extract('debugRuntimeClasspath'),
                    ]
                    new File(outPath.toString()).setText(JsonOutput.prettyPrint(JsonOutput.toJson(payload)), 'UTF-8')
                }
            }
        }
    }
}
"""


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def verify_builtin_license_registry() -> list[dict]:
    """Verify integrity and SHA-256 digests of all built-in canonical license texts."""
    errors: list[dict] = []
    if set(DOCUMENT_TEXTS.keys()) != set(EXPECTED_DOCUMENT_SHA256.keys()):
        errors.append({
            "kind": "builtin_registry_key_mismatch",
            "documents": sorted(DOCUMENT_TEXTS.keys()),
            "expected": sorted(EXPECTED_DOCUMENT_SHA256.keys()),
        })
    for key, text in DOCUMENT_TEXTS.items():
        if not isinstance(text, str) or len(text) <= 500:
            errors.append({"kind": "builtin_document_too_short", "document_key": key})
            continue
        actual = sha256_text(text)
        expected = EXPECTED_DOCUMENT_SHA256.get(key)
        if actual != expected:
            errors.append({
                "kind": "builtin_document_sha256_mismatch",
                "document_key": key,
                "expected": expected,
                "actual": actual,
            })
    for lic_id, spec in STANDARD_LICENSE_SPECS.items():
        if lic_id not in COMPATIBLE_LICENSE_WHITELIST:
            errors.append({"kind": "standard_spec_not_whitelisted", "license": lic_id})
        if not str(spec.get("url", "")).startswith("https://"):
            errors.append({"kind": "invalid_standard_spec_url", "license": lic_id})
        for doc_key in spec.get("document_keys", ()):
            if doc_key not in DOCUMENT_TEXTS:
                errors.append({"kind": "missing_standard_spec_document", "license": lic_id, "document_key": doc_key})
    return errors


def resolve_standard_license(license_id: str) -> dict:
    """Resolve a built-in standard license specification with canonical URL, full texts, and SHA-256 digests."""
    key = (license_id or "").strip()
    if key.lower() in FORBIDDEN_GPL2_ONLY_IDENTIFIERS:
        raise ValueError(f"License {license_id!r} is forbidden (conflicts with Apache-2.0 patent clauses)")
    spec = STANDARD_LICENSE_SPECS.get(key)
    if spec is None:
        raise ValueError(f"No built-in standard license text registered for {license_id!r}")
    docs = []
    for doc_key in spec["document_keys"]:
        text = DOCUMENT_TEXTS[doc_key]
        docs.append({
            "key": doc_key,
            "sha256": EXPECTED_DOCUMENT_SHA256[doc_key],
            "text": text,
        })
    return {
        "requested": key,
        "spdx": spec["spdx"],
        "url": spec["url"],
        "documents": docs,
    }


def is_maven_code_coordinate(entry_id: str) -> bool:
    parts = entry_id.split(":")
    return len(parts) == 3 and parts[0] not in {"project", "reference", "doc", "catalog"}


def validate_license_entry(entry: dict, documents: dict[str, str]) -> list[dict]:
    """Validate an entry against the GPL-3.0 + Apache-2.0 compatibility whitelist and obligation bans."""
    errors: list[dict] = []
    lib_id = str(entry.get("id", "") or "")
    name = str(entry.get("name", "") or "")
    raw_license = entry.get("license")
    lic = raw_license.strip() if isinstance(raw_license, str) else ""
    lic_lower = lic.lower()
    lic_url = str(entry.get("licenseUrl", "") or "").strip()

    combined_identity = f"{lib_id} {name} {lic} {lic_url}".lower()
    if any(token in combined_identity for token in FORBIDDEN_UPSTREAM_TOKENS) or "irdb" == lic_lower or "custom" in lic_lower:
        errors.append({
            "kind": "forbidden_custom_license",
            "id": lib_id,
            "license": lic,
            "reason": "custom_irdb_or_nonstandard_obligations",
        })

    if not lic:
        errors.append({
            "kind": "incompatible_license",
            "id": lib_id,
            "license": lic,
            "reason": "blank_or_missing_license",
        })
    elif lic_lower in FORBIDDEN_GPL2_ONLY_IDENTIFIERS or ("gpl-2.0" in lic_lower and "or-later" not in lic_lower):
        errors.append({
            "kind": "incompatible_license",
            "id": lib_id,
            "license": lic,
            "reason": "gpl_2_0_only_conflicts_with_apache_2_0",
        })
    elif lic not in COMPATIBLE_LICENSE_WHITELIST:
        errors.append({
            "kind": "incompatible_license",
            "id": lib_id,
            "license": lic,
            "reason": "not_in_gpl3_apache2_whitelist",
        })
    elif lic in COMPATIBLE_DOC_REFERENCE_LICENSES and is_maven_code_coordinate(lib_id):
        errors.append({
            "kind": "incompatible_license",
            "id": lib_id,
            "license": lic,
            "reason": "doc_reference_license_on_code_dependency",
        })

    doc_refs = entry.get("documents", [])
    resolved_texts: list[str] = []
    for doc_id in doc_refs if isinstance(doc_refs, list) else []:
        doc_text = documents.get(doc_id)
        if isinstance(doc_text, str):
            resolved_texts.append(doc_text)
            for reason, pattern in FORBIDDEN_OBLIGATION_PATTERNS:
                if pattern.search(doc_text):
                    errors.append({
                        "kind": "forbidden_license_obligation",
                        "id": lib_id,
                        "document": doc_id,
                        "reason": reason,
                    })

    if lic in STANDARD_LICENSE_SPECS and resolved_texts:
        spec = STANDARD_LICENSE_SPECS[lic]
        if not (lic_url.startswith("http://") or lic_url.startswith("https://")):
            errors.append({
                "kind": "missing_or_invalid_license_url",
                "id": lib_id,
                "license": lic,
                "licenseUrl": lic_url,
            })
        req_key = spec["required_text_key"]
        expected_hash = EXPECTED_DOCUMENT_SHA256[req_key]
        canonical_text = DOCUMENT_TEXTS[req_key]
        has_complete_standard_text = (
            expected_hash in doc_refs
            or any(canonical_text in text for text in resolved_texts)
        )
        if not has_complete_standard_text:
            errors.append({
                "kind": "incomplete_standard_license_text",
                "id": lib_id,
                "license": lic,
                "expected_document_key": req_key,
            })
        if lic == "LGPL-2.1-only" and not any(LGPL_2_1_ONLY_SECTION3_GPL3_RE.search(t) for t in resolved_texts):
            errors.append({
                "kind": "incompatible_license",
                "id": lib_id,
                "license": lic,
                "reason": "lgpl_2_1_only_missing_section3_gpl3_election",
            })

    return errors


def gradle_cache_root() -> Path:
    gradle_home = os.environ.get("GRADLE_USER_HOME")
    base = Path(gradle_home) if gradle_home else (Path.home() / ".gradle")
    return base / "caches/modules-2/files-2.1"


def read_pom_metadata(group: str, module: str, version: str, cache_root: Path) -> tuple[str, list[tuple[str, str]]]:
    artifact_dir = cache_root / group / module / version
    if not artifact_dir.is_dir():
        return "", []
    poms = sorted(artifact_dir.glob("*/*.pom"))
    if not poms:
        return "", []
    try:
        root = ET.parse(poms[0]).getroot()
    except ET.ParseError:
        return "", []
    ns = {"m": root.tag.split("}")[0].strip("{")} if "}" in root.tag else {}
    prefix = "m:" if ns else ""
    name = (root.findtext(f"{prefix}name", default="", namespaces=ns) or "").strip()
    licenses: list[tuple[str, str]] = []
    for lic in root.findall(f"{prefix}licenses/{prefix}license", ns):
        lic_name = (lic.findtext(f"{prefix}name", default="", namespaces=ns) or "").strip()
        lic_url = (lic.findtext(f"{prefix}url", default="", namespaces=ns) or "").strip()
        licenses.append((lic_name, lic_url))
    return name, licenses


def normalize_license(
    group: str,
    module: str,
    pom_licenses: Sequence[tuple[str, str]],
) -> tuple[str, str, tuple[str, ...]]:
    override = ARTIFACT_OVERRIDES.get((group, module), {})
    if "license" in override and "document" in override:
        return override["license"], override.get("licenseUrl", ""), (override["document"],)

    for lic_name, lic_url in pom_licenses:
        combined = f"{lic_name} {lic_url}".lower()
        if "probonopd/irdb" in combined:
            raise ValueError(f"Forbidden non-standard upstream license for {group}:{module}: {pom_licenses!r}")
        if ("gpl-2.0-only" in combined or "gplv2-only" in combined) or (
            ("gpl-2.0" in combined or "gplv2" in combined or "general public license, version 2" in combined)
            and "or later" not in combined
            and "or-later" not in combined
            and "classpath" not in combined
        ):
            raise ValueError(f"Incompatible GPL-2.0-only license for {group}:{module}: {pom_licenses!r}")
        if "lgpl-2.1" in combined or "lesser general public license, version 2.1" in combined or "lgplv2.1" in combined:
            if "only" in combined and "or later" not in combined and "or-later" not in combined:
                raise ValueError(
                    f"LGPL-2.1-only requires explicit Section 3 GPLv3 relicensing review/override for {group}:{module}: {pom_licenses!r}"
                )
            return "LGPL-2.1-or-later", lic_url or LGPL_2_1_URL, ("lgpl_2_1",)
        if "lgpl-3.0" in combined or "lesser general public license, version 3" in combined or "lgplv3" in combined:
            spdx = "LGPL-3.0-only" if ("only" in combined and "or-later" not in combined and "or later" not in combined) else "LGPL-3.0-or-later"
            return spdx, lic_url or LGPL_3_0_URL, ("lgpl_3_0", "gpl_3_0")
        if "gpl-3.0" in combined or "general public license, version 3" in combined or "gplv3" in combined:
            spdx = "GPL-3.0-only" if ("only" in combined and "or-later" not in combined and "or later" not in combined) else "GPL-3.0-or-later"
            return spdx, lic_url or GPL_3_0_URL, ("gpl_3_0",)
        if ("gpl-2.0-or-later" in combined) or (
            ("gpl-2.0" in combined or "gplv2" in combined) and ("or-later" in combined or "or later" in combined)
        ):
            return "GPL-2.0-or-later", lic_url or GPL_2_0_URL, ("gpl_2_0",)
        if "cc0-1.0" in combined or "publicdomain/zero/1.0" in combined:
            return "CC0-1.0", lic_url or CC0_1_0_URL, ("cc0_1_0",)
        if "bsd-3" in combined or "bsd 3" in combined:
            return "BSD-3-Clause", lic_url or BSD_3_URL, ("bsd_3_protobuf",)
        if "apache" in combined:
            return "Apache-2.0", override.get("licenseUrl") or lic_url or APACHE_2_0_URL, ("apache_2_0",)

    # Known Apache-2.0 ecosystems whose older POMs omit <licenses>.
    if (
        group.startswith("androidx.")
        or group.startswith("org.jetbrains.")
        or group in {"org.jetbrains", "org.jspecify", "com.google.guava", "io.insert-koin", "co.touchlab"}
    ):
        return "Apache-2.0", override.get("licenseUrl", APACHE_2_0_URL), ("apache_2_0",)

    raise ValueError(f"Unable to determine compatible license for {group}:{module} (POM licenses: {pom_licenses!r})")


def resolve_runtime_artifacts_via_gradle(repo_root: Path = ROOT) -> dict:
    wrapper = str(repo_root / "gradlew.bat") if os.name == "nt" else "./gradlew"
    with tempfile.TemporaryDirectory(prefix="rimoat-license-sync-") as tmp:
        init_file = Path(tmp) / "init.gradle"
        out_file = Path(tmp) / "artifacts.json"
        init_file.write_text(GRADLE_EXPORT_INIT, encoding="utf-8")
        proc = subprocess.run(
            [
                wrapper,
                ":app:exportRuntimeLicenseArtifacts",
                "-I",
                str(init_file),
                f"-PlicenseArtifactsOut={out_file}",
                "--no-configuration-cache",
                "--console=plain",
                "-q",
            ],
            cwd=repo_root,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if proc.returncode != 0:
            raise RuntimeError(
                f"Gradle artifact export failed (exit {proc.returncode}):\n{proc.stderr or proc.stdout}"
            )
        return json.loads(out_file.read_text(encoding="utf-8"))


def build_standard_license_registry_metadata() -> dict[str, dict]:
    registry: dict[str, dict] = {}
    for lic_key, spec in sorted(STANDARD_LICENSE_SPECS.items()):
        registry[lic_key] = {
            "spdx": spec["spdx"],
            "url": spec["url"],
            "documentSha256": [EXPECTED_DOCUMENT_SHA256[k] for k in spec["document_keys"]],
        }
    return registry


def _register_reference_entry(entry_spec: dict, documents: dict[str, str]) -> dict:
    lic_id = entry_spec["license"]
    spec = STANDARD_LICENSE_SPECS.get(lic_id)
    lic_url = entry_spec.get("licenseUrl") or (spec["url"] if spec else "")
    doc_hashes: list[str] = []

    if "notice_header" in entry_spec and spec is not None:
        header = entry_spec["notice_header"].strip()
        primary_key = spec["document_keys"][0]
        full_notice = f"{header}\n\n{DOCUMENT_TEXTS[primary_key]}"
        digest = sha256_text(full_notice)
        documents[digest] = full_notice
        doc_hashes.append(digest)
        for extra_key in spec["document_keys"][1:]:
            extra_text = DOCUMENT_TEXTS[extra_key]
            extra_digest = sha256_text(extra_text)
            documents[extra_digest] = extra_text
            doc_hashes.append(extra_digest)
    else:
        doc_keys: Sequence[str]
        if "document_keys" in entry_spec:
            doc_keys = entry_spec["document_keys"]
        elif "document_key" in entry_spec:
            doc_keys = (entry_spec["document_key"],)
        elif spec is not None:
            doc_keys = spec["document_keys"]
        else:
            raise ValueError(f"Reference entry {entry_spec.get('id')!r} has no document_key or standard license spec")
        for key in doc_keys:
            text = DOCUMENT_TEXTS[key]
            digest = sha256_text(text)
            documents[digest] = text
            doc_hashes.append(digest)

    canonical_spdx = spec["spdx"] if (spec is not None and lic_id in {"GPL-3.0", "LGPL-3.0"}) else lic_id
    return {
        "id": entry_spec["id"],
        "name": entry_spec["name"],
        "version": entry_spec["version"],
        "license": canonical_spdx,
        "licenseUrl": lic_url,
        "debugOnly": bool(entry_spec.get("debugOnly", False)),
        "documents": doc_hashes,
    }


def build_catalog(artifacts_payload: dict, cache_root: Path | None = None) -> dict:
    resolved_cache = cache_root if cache_root is not None else gradle_cache_root()
    release_items = artifacts_payload.get("release", [])
    debug_items = artifacts_payload.get("debug", [])

    release_ids = {f"{item['group']}:{item['module']}:{item['version']}" for item in release_items}
    combined: list[tuple[dict, bool]] = [(item, False) for item in release_items]
    for item in debug_items:
        coord = f"{item['group']}:{item['module']}:{item['version']}"
        if coord not in release_ids:
            combined.append((item, True))

    documents: dict[str, str] = {}
    libraries: list[dict] = []

    def register_documents(doc_keys: Sequence[str]) -> list[str]:
        hashes: list[str] = []
        for doc_key in doc_keys:
            text = DOCUMENT_TEXTS[doc_key]
            digest = sha256_text(text)
            documents[digest] = text
            hashes.append(digest)
        return hashes

    for item, debug_only in combined:
        group = item["group"]
        module = item["module"]
        version = item["version"]
        coord = f"{group}:{module}:{version}"
        pom_name, pom_licenses = read_pom_metadata(group, module, version, resolved_cache)
        override = ARTIFACT_OVERRIDES.get((group, module), {})
        name = override.get("name") or pom_name or f"{group}:{module}"
        lic_spdx, lic_url, doc_keys = normalize_license(group, module, pom_licenses)
        doc_hashes = register_documents(doc_keys)
        libraries.append({
            "id": coord,
            "name": name,
            "version": version,
            "license": lic_spdx,
            "licenseUrl": lic_url,
            "debugOnly": debug_only,
            "documents": doc_hashes,
        })

    libraries.append(_register_reference_entry(PROJECT_LICENSE_ENTRY, documents))
    for ref in PROTOCOL_REFERENCE_ENTRIES:
        libraries.append(_register_reference_entry(ref, documents))
    for upstream in UPSTREAM_ATTRIBUTION_ENTRIES:
        libraries.append(_register_reference_entry(upstream, documents))

    libraries.sort(key=lambda entry: (entry["name"].lower(), entry["id"]))
    ordered_documents = {k: documents[k] for k in sorted(documents.keys())}
    return {
        "projectLicense": {
            "id": PROJECT_LICENSE_ID,
            "spdx": PROJECT_SPDX_LICENSE,
            "url": GPL_3_0_URL,
            "documentSha256": EXPECTED_DOCUMENT_SHA256["gpl_3_0"],
        },
        "compatibleLicenses": sorted(COMPATIBLE_LICENSE_WHITELIST),
        "standardLicenses": build_standard_license_registry_metadata(),
        "libraries": libraries,
        "documents": ordered_documents,
        "textSources": TEXT_SOURCES,
    }


def _parse_version_tuple(version: str) -> tuple[int, ...]:
    parts = re.findall(r"\d+", version.split("-", 1)[0])
    return tuple(int(p) for p in parts) if parts else (0,)


def _normalize_catalog_alias(name: str) -> str:
    return name.replace("_", "-").replace(".", "-")


def _load_version_catalog(repo_root: Path) -> tuple[dict[str, str], dict[str, tuple[str, str, str]]]:
    """Load [versions] and [libraries] from gradle/libs.versions.toml keyed by normalized alias."""
    catalog_file = repo_root / "gradle/libs.versions.toml"
    if not catalog_file.is_file():
        return {}, {}
    data = tomllib.loads(catalog_file.read_text(encoding="utf-8"))
    versions = {
        str(k): str(v)
        for k, v in data.get("versions", {}).items()
        if isinstance(v, str)
    }
    libraries: dict[str, tuple[str, str, str]] = {}
    for key, spec in data.get("libraries", {}).items():
        if isinstance(spec, str):
            parts = spec.split(":")
            if len(parts) < 2:
                continue
            group, module = parts[0], parts[1]
            version = parts[2] if len(parts) >= 3 else ""
        elif isinstance(spec, dict):
            if "module" in spec and isinstance(spec["module"], str) and ":" in spec["module"]:
                group, module = spec["module"].split(":", 1)
            else:
                group = str(spec.get("group", ""))
                module = str(spec.get("name", ""))
            raw_ver = spec.get("version")
            if isinstance(raw_ver, dict) and "ref" in raw_ver:
                ref_key = str(raw_ver["ref"])
                version = versions.get(ref_key, "")
            elif isinstance(raw_ver, str):
                version = raw_ver
            else:
                # BOM-managed dependency without an explicit version in libs.versions.toml.
                version = ""
        else:
            continue
        if not group or not module:
            continue
        libraries[_normalize_catalog_alias(str(key))] = (group, module, version)
    return versions, libraries


def _record_declared_dependency(
    declared: dict[tuple[str, str], tuple[str, bool]],
    scope: str,
    group: str,
    module: str,
    version: str,
) -> None:
    if module.endswith("-bom"):
        return
    is_debug_only = scope == "debugImplementation"
    key = (group, module)
    if key not in declared:
        declared[key] = (version, is_debug_only)
    else:
        existing_ver, existing_dbg = declared[key]
        chosen_ver = version if (not existing_ver or (version and _parse_version_tuple(version) > _parse_version_tuple(existing_ver))) else existing_ver
        declared[key] = (chosen_ver, existing_dbg and is_debug_only)


def _extract_declared_runtime_dependencies(repo_root: Path) -> list[tuple[str, str, str, bool]]:
    """Extract direct runtime/debugImplementation dependencies from module build.gradle.kts files."""
    declared: dict[tuple[str, str], tuple[str, bool]] = {}
    val_re = re.compile(r'val\s+(\w+)\s*=\s*"([^"]+)"')
    coord_re = re.compile(r'\b(implementation|api|debugImplementation)\s*\(\s*"([^":]+):([^":]+):([^"]+)"\s*\)')
    alias_re = re.compile(r'\b(implementation|api|debugImplementation)\s*\(\s*libs\.([A-Za-z0-9_.]+)\s*\)')
    _, catalog_libs = _load_version_catalog(repo_root)

    for gradle_file in sorted(repo_root.glob("*/build.gradle.kts")):
        text = gradle_file.read_text(encoding="utf-8")
        variables = dict(val_re.findall(text))
        for scope, group, module, raw_version in coord_re.findall(text):
            version = raw_version
            for var_name, var_value in variables.items():
                version = version.replace(f"${{{var_name}}}", var_value).replace(f"${var_name}", var_value)
            if "$" in version:
                continue
            _record_declared_dependency(declared, scope, group, module, version)
        for scope, alias in alias_re.findall(text):
            resolved = catalog_libs.get(_normalize_catalog_alias(alias))
            if resolved is None:
                continue
            group, module, version = resolved
            _record_declared_dependency(declared, scope, group, module, version)

    return [(g, m, v, dbg) for (g, m), (v, dbg) in sorted(declared.items())]


def check_root_license_file(repo_root: Path = ROOT, *, require_present: bool = True) -> list[dict]:
    """Verify the repository root LICENSE file contains the verbatim FSF GPL-3.0 text."""
    license_file = repo_root / "LICENSE"
    if not license_file.is_file():
        return [{"kind": "missing_root_license", "path": str(license_file)}] if require_present else []
    normalized = license_file.read_text(encoding="utf-8").replace("\r\n", "\n")
    stripped = normalized.rstrip("\n")
    errors: list[dict] = []
    if sha256_text(stripped) != EXPECTED_DOCUMENT_SHA256["gpl_3_0"]:
        errors.append({
            "kind": "invalid_root_license_sha256",
            "expected": EXPECTED_DOCUMENT_SHA256["gpl_3_0"],
            "actual": sha256_text(stripped),
        })
    if "GNU GENERAL PUBLIC LICENSE" not in stripped or "Version 3, 29 June 2007" not in stripped:
        errors.append({"kind": "missing_gpl3_header"})
    if "END OF TERMS AND CONDITIONS" not in stripped or "How to Apply These Terms to Your New Programs" not in stripped:
        errors.append({"kind": "missing_gpl3_footer"})
    return errors


def check_catalog(repo_root: Path = ROOT, catalog_path: Path | None = None) -> dict:
    target = catalog_path if catalog_path is not None else (repo_root / "app/src/main/assets/open_source_licenses.json")
    errors: list[dict] = list(verify_builtin_license_registry())
    errors.extend(check_root_license_file(repo_root, require_present=(catalog_path is None)))

    if not target.is_file():
        return {"status": "FAIL", "errors": errors + [{"kind": "missing_catalog", "path": str(target)}]}

    try:
        catalog = json.loads(target.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        return {"status": "FAIL", "errors": errors + [{"kind": "invalid_json", "detail": str(exc)}]}

    libraries = catalog.get("libraries", [])
    documents = catalog.get("documents", {})
    if not isinstance(libraries, list) or not libraries:
        errors.append({"kind": "empty_libraries"})
    if not isinstance(documents, dict) or not documents:
        errors.append({"kind": "empty_documents"})

    seen_ids: set[str] = set()
    used_docs: set[str] = set()
    by_group_module: dict[tuple[str, str], list[dict]] = {}

    for entry in libraries if isinstance(libraries, list) else []:
        lib_id = entry.get("id", "")
        if not lib_id or lib_id in seen_ids:
            errors.append({"kind": "duplicate_or_empty_id", "id": lib_id})
        seen_ids.add(lib_id)

        for obsolete_prefix in OBSOLETE_ARTIFACTS:
            if lib_id.startswith(obsolete_prefix):
                errors.append({"kind": "obsolete_dependency_present", "id": lib_id})

        for field in ("name", "version", "license"):
            if not isinstance(entry.get(field), str) or not entry[field].strip():
                errors.append({"kind": "missing_field", "id": lib_id, "field": field})

        doc_refs = entry.get("documents", [])
        if not doc_refs:
            errors.append({"kind": "missing_document_refs", "id": lib_id})
        for doc_id in doc_refs:
            used_docs.add(doc_id)
            doc_text = documents.get(doc_id) if isinstance(documents, dict) else None
            if not isinstance(doc_text, str) or len(doc_text) <= 500:
                errors.append({"kind": "missing_or_short_document", "id": lib_id, "document": doc_id})

        if isinstance(documents, dict):
            errors.extend(validate_license_entry(entry, documents))

        parts = lib_id.split(":")
        if len(parts) == 3 and parts[0] not in {"project", "reference", "doc", "catalog"}:
            by_group_module.setdefault((parts[0], parts[1]), []).append(entry)

    if isinstance(documents, dict):
        for doc_id, doc_text in documents.items():
            if doc_id not in used_docs:
                errors.append({"kind": "unreferenced_document", "document": doc_id})
            expected_hash = sha256_text(doc_text)
            if doc_id != expected_hash:
                errors.append({"kind": "document_hash_mismatch", "document": doc_id, "expected": expected_hash})

    # Verify deterministic alphabetical ordering.
    if isinstance(libraries, list):
        expected_order = sorted(libraries, key=lambda e: (str(e.get("name", "")).lower(), str(e.get("id", ""))))
        if [e.get("id") for e in libraries] != [e.get("id") for e in expected_order]:
            errors.append({"kind": "libraries_not_sorted"})

    # Verify project self-license entry is registered under GPL-3.0-or-later.
    project_entries = [e for e in (libraries if isinstance(libraries, list) else []) if e.get("id") == PROJECT_LICENSE_ID]
    if len(project_entries) != 1:
        errors.append({"kind": "missing_project_license_entry", "id": PROJECT_LICENSE_ID})
    elif project_entries[0].get("license") != PROJECT_SPDX_LICENSE:
        errors.append({
            "kind": "invalid_project_license_spdx",
            "expected": PROJECT_SPDX_LICENSE,
            "actual": project_entries[0].get("license"),
        })

    # Verify every direct runtime dependency declared in module build.gradle.kts files is covered at >= declared version.
    declared_dependencies = _extract_declared_runtime_dependencies(repo_root)
    if not declared_dependencies:
        errors.append({"kind": "no_declared_dependencies_extracted"})
    for group, module, declared_ver, debug_only in declared_dependencies:
        candidates = (
            by_group_module.get((group, module), [])
            + by_group_module.get((group, f"{module}-android"), [])
            + by_group_module.get((group, f"{module}-jvm"), [])
        )
        if not candidates:
            errors.append({
                "kind": "missing_declared_dependency",
                "dependency": f"{group}:{module}:{declared_ver or 'bom'}",
            })
            continue
        matched = any(
            (not declared_ver or _parse_version_tuple(c["version"]) >= _parse_version_tuple(declared_ver))
            and (debug_only or not c.get("debugOnly", False))
            for c in candidates
        )
        if not matched:
            errors.append({
                "kind": "outdated_or_mismatched_dependency",
                "dependency": f"{group}:{module}:{declared_ver or 'bom'}",
                "catalog_versions": [c["version"] for c in candidates],
            })

    # Verify docs/USB_IR_PROTOCOLS.md and upstream attribution references are present.
    for ref in (*PROTOCOL_REFERENCE_ENTRIES, *UPSTREAM_ATTRIBUTION_ENTRIES):
        if ref["id"] not in seen_ids:
            errors.append({"kind": "missing_protocol_reference", "id": ref["id"]})

    return {
        "status": "PASS" if not errors else "FAIL",
        "project_license": PROJECT_SPDX_LICENSE,
        "libraries_count": len(libraries) if isinstance(libraries, list) else 0,
        "documents_count": len(documents) if isinstance(documents, dict) else 0,
        "builtin_standard_licenses": len(STANDARD_LICENSE_SPECS),
        "compatible_whitelist_count": len(COMPATIBLE_LICENSE_WHITELIST),
        "errors": errors,
    }


def main(argv: Sequence[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Sync and validate app/src/main/assets/open_source_licenses.json.")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true", help="Validate open_source_licenses.json (default).")
    mode.add_argument("--sync", action="store_true", help="Resolve Gradle runtime artifacts and rewrite open_source_licenses.json.")
    parser.add_argument("--repo-root", type=Path, default=ROOT, help="Repository root directory.")
    args = parser.parse_args(argv)

    repo_root = args.repo_root.resolve()
    target = repo_root / "app/src/main/assets/open_source_licenses.json"

    if args.sync:
        payload = resolve_runtime_artifacts_via_gradle(repo_root)
        catalog = build_catalog(payload)
        target.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    report = check_catalog(repo_root, target if args.repo_root != ROOT else None)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
