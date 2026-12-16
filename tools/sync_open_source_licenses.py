"""Synchronize and validate app/src/main/assets/open_source_licenses.json.

Usage:
    python -B tools/sync_open_source_licenses.py          # Validate catalog against Gradle declarations & references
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
from typing import Sequence
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
CATALOG_PATH = ROOT / "app/src/main/assets/open_source_licenses.json"
PROTOCOLS_DOC = ROOT / "docs/USB_IR_PROTOCOLS.md"

APACHE_2_0_URL = "http://www.apache.org/licenses/LICENSE-2.0.txt"
APACHE_2_0_HTTPS_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt"
BSD_3_URL = "https://opensource.org/licenses/BSD-3-Clause"
USB_SERIAL_MIT_URL = "https://raw.githubusercontent.com/mik3y/usb-serial-for-android/v3.9.0/LICENSE.txt"
YS_IRTM_MIT_URL = "https://raw.githubusercontent.com/mcauser/micropython-ys-irtm/master/LICENSE.txt"
CC_BY_SA_3_0_URL = "https://creativecommons.org/licenses/by-sa/3.0/legalcode.txt"

APACHE_2_0_TEXT = 'Apache License\n                           Version 2.0, January 2004\n                        http://www.apache.org/licenses/\n\n   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION\n\n   1. Definitions.\n\n      "License" shall mean the terms and conditions for use, reproduction,\n      and distribution as defined by Sections 1 through 9 of this document.\n\n      "Licensor" shall mean the copyright owner or entity authorized by\n      the copyright owner that is granting the License.\n\n      "Legal Entity" shall mean the union of the acting entity and all\n      other entities that control, are controlled by, or are under common\n      control with that entity. For the purposes of this definition,\n      "control" means (i) the power, direct or indirect, to cause the\n      direction or management of such entity, whether by contract or\n      otherwise, or (ii) ownership of fifty percent (50%) or more of the\n      outstanding shares, or (iii) beneficial ownership of such entity.\n\n      "You" (or "Your") shall mean an individual or Legal Entity\n      exercising permissions granted by this License.\n\n      "Source" form shall mean the preferred form for making modifications,\n      including but not limited to software source code, documentation\n      source, and configuration files.\n\n      "Object" form shall mean any form resulting from mechanical\n      transformation or translation of a Source form, including but\n      not limited to compiled object code, generated documentation,\n      and conversions to other media types.\n\n      "Work" shall mean the work of authorship, whether in Source or\n      Object form, made available under the License, as indicated by a\n      copyright notice that is included in or attached to the work\n      (an example is provided in the Appendix below).\n\n      "Derivative Works" shall mean any work, whether in Source or Object\n      form, that is based on (or derived from) the Work and for which the\n      editorial revisions, annotations, elaborations, or other modifications\n      represent, as a whole, an original work of authorship. For the purposes\n      of this License, Derivative Works shall not include works that remain\n      separable from, or merely link (or bind by name) to the interfaces of,\n      the Work and Derivative Works thereof.\n\n      "Contribution" shall mean any work of authorship, including\n      the original version of the Work and any modifications or additions\n      to that Work or Derivative Works thereof, that is intentionally\n      submitted to Licensor for inclusion in the Work by the copyright owner\n      or by an individual or Legal Entity authorized to submit on behalf of\n      the copyright owner. For the purposes of this definition, "submitted"\n      means any form of electronic, verbal, or written communication sent\n      to the Licensor or its representatives, including but not limited to\n      communication on electronic mailing lists, source code control systems,\n      and issue tracking systems that are managed by, or on behalf of, the\n      Licensor for the purpose of discussing and improving the Work, but\n      excluding communication that is conspicuously marked or otherwise\n      designated in writing by the copyright owner as "Not a Contribution."\n\n      "Contributor" shall mean Licensor and any individual or Legal Entity\n      on behalf of whom a Contribution has been received by Licensor and\n      subsequently incorporated within the Work.\n\n   2. Grant of Copyright License. Subject to the terms and conditions of\n      this License, each Contributor hereby grants to You a perpetual,\n      worldwide, non-exclusive, no-charge, royalty-free, irrevocable\n      copyright license to reproduce, prepare Derivative Works of,\n      publicly display, publicly perform, sublicense, and distribute the\n      Work and such Derivative Works in Source or Object form.\n\n   3. Grant of Patent License. Subject to the terms and conditions of\n      this License, each Contributor hereby grants to You a perpetual,\n      worldwide, non-exclusive, no-charge, royalty-free, irrevocable\n      (except as stated in this section) patent license to make, have made,\n      use, offer to sell, sell, import, and otherwise transfer the Work,\n      where such license applies only to those patent claims licensable\n      by such Contributor that are necessarily infringed by their\n      Contribution(s) alone or by combination of their Contribution(s)\n      with the Work to which such Contribution(s) was submitted. If You\n      institute patent litigation against any entity (including a\n      cross-claim or counterclaim in a lawsuit) alleging that the Work\n      or a Contribution incorporated within the Work constitutes direct\n      or contributory patent infringement, then any patent licenses\n      granted to You under this License for that Work shall terminate\n      as of the date such litigation is filed.\n\n   4. Redistribution. You may reproduce and distribute copies of the\n      Work or Derivative Works thereof in any medium, with or without\n      modifications, and in Source or Object form, provided that You\n      meet the following conditions:\n\n      (a) You must give any other recipients of the Work or\n          Derivative Works a copy of this License; and\n\n      (b) You must cause any modified files to carry prominent notices\n          stating that You changed the files; and\n\n      (c) You must retain, in the Source form of any Derivative Works\n          that You distribute, all copyright, patent, trademark, and\n          attribution notices from the Source form of the Work,\n          excluding those notices that do not pertain to any part of\n          the Derivative Works; and\n\n      (d) If the Work includes a "NOTICE" text file as part of its\n          distribution, then any Derivative Works that You distribute must\n          include a readable copy of the attribution notices contained\n          within such NOTICE file, excluding those notices that do not\n          pertain to any part of the Derivative Works, in at least one\n          of the following places: within a NOTICE text file distributed\n          as part of the Derivative Works; within the Source form or\n          documentation, if provided along with the Derivative Works; or,\n          within a display generated by the Derivative Works, if and\n          wherever such third-party notices normally appear. The contents\n          of the NOTICE file are for informational purposes only and\n          do not modify the License. You may add Your own attribution\n          notices within Derivative Works that You distribute, alongside\n          or as an addendum to the NOTICE text from the Work, provided\n          that such additional attribution notices cannot be construed\n          as modifying the License.\n\n      You may add Your own copyright statement to Your modifications and\n      may provide additional or different license terms and conditions\n      for use, reproduction, or distribution of Your modifications, or\n      for any such Derivative Works as a whole, provided Your use,\n      reproduction, and distribution of the Work otherwise complies with\n      the conditions stated in this License.\n\n   5. Submission of Contributions. Unless You explicitly state otherwise,\n      any Contribution intentionally submitted for inclusion in the Work\n      by You to the Licensor shall be under the terms and conditions of\n      this License, without any additional terms or conditions.\n      Notwithstanding the above, nothing herein shall supersede or modify\n      the terms of any separate license agreement you may have executed\n      with Licensor regarding such Contributions.\n\n   6. Trademarks. This License does not grant permission to use the trade\n      names, trademarks, service marks, or product names of the Licensor,\n      except as required for reasonable and customary use in describing the\n      origin of the Work and reproducing the content of the NOTICE file.\n\n   7. Disclaimer of Warranty. Unless required by applicable law or\n      agreed to in writing, Licensor provides the Work (and each\n      Contributor provides its Contributions) on an "AS IS" BASIS,\n      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or\n      implied, including, without limitation, any warranties or conditions\n      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A\n      PARTICULAR PURPOSE. You are solely responsible for determining the\n      appropriateness of using or redistributing the Work and assume any\n      risks associated with Your exercise of permissions under this License.\n\n   8. Limitation of Liability. In no event and under no legal theory,\n      whether in tort (including negligence), contract, or otherwise,\n      unless required by applicable law (such as deliberate and grossly\n      negligent acts) or agreed to in writing, shall any Contributor be\n      liable to You for damages, including any direct, indirect, special,\n      incidental, or consequential damages of any character arising as a\n      result of this License or out of the use or inability to use the\n      Work (including but not limited to damages for loss of goodwill,\n      work stoppage, computer failure or malfunction, or any and all\n      other commercial damages or losses), even if such Contributor\n      has been advised of the possibility of such damages.\n\n   9. Accepting Warranty or Additional Liability. While redistributing\n      the Work or Derivative Works thereof, You may choose to offer,\n      and charge a fee for, acceptance of support, warranty, indemnity,\n      or other liability obligations and/or rights consistent with this\n      License. However, in accepting such obligations, You may act only\n      on Your own behalf and on Your sole responsibility, not on behalf\n      of any other Contributor, and only if You agree to indemnify,\n      defend, and hold each Contributor harmless for any liability\n      incurred by, or claims asserted against, such Contributor by reason\n      of your accepting any such warranty or additional liability.\n\n   END OF TERMS AND CONDITIONS\n\n   APPENDIX: How to apply the Apache License to your work.\n\n      To apply the Apache License to your work, attach the following\n      boilerplate notice, with the fields enclosed by brackets "[]"\n      replaced with your own identifying information. (Don\'t include\n      the brackets!)  The text should be enclosed in the appropriate\n      comment syntax for the file format. We also recommend that a\n      file or class name and description of purpose be included on the\n      same "printed page" as the copyright notice for easier\n      identification within third-party archives.\n\n   Copyright [yyyy] [name of copyright owner]\n\n   Licensed under the Apache License, Version 2.0 (the "License");\n   you may not use this file except in compliance with the License.\n   You may obtain a copy of the License at\n\n       http://www.apache.org/licenses/LICENSE-2.0\n\n   Unless required by applicable law or agreed to in writing, software\n   distributed under the License is distributed on an "AS IS" BASIS,\n   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.\n   See the License for the specific language governing permissions and\n   limitations under the License.'

BSD_3_PROTOBUF_TEXT = 'Copyright 2008 Google Inc.  All rights reserved.\n\nRedistribution and use in source and binary forms, with or without\nmodification, are permitted provided that the following conditions are\nmet:\n\n    * Redistributions of source code must retain the above copyright\nnotice, this list of conditions and the following disclaimer.\n    * Redistributions in binary form must reproduce the above\ncopyright notice, this list of conditions and the following disclaimer\nin the documentation and/or other materials provided with the\ndistribution.\n    * Neither the name of Google Inc. nor the names of its\ncontributors may be used to endorse or promote products derived from\nthis software without specific prior written permission.\n\nTHIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS\n"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT\nLIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR\nA PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT\nOWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,\nSPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT\nLIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,\nDATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY\nTHEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT\n(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE\nOF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.\n\nCode generated by the Protocol Buffer compiler is owned by the owner\nof the input file used when generating it.  This code is not\nstandalone and requires a support library to be linked with it.  This\nsupport library is itself covered by the above license.'

MIT_USB_SERIAL_TEXT = 'MIT License\n\nCopyright (c) 2011-2013 Google Inc.\nCopyright (c) 2013 Mike Wakerly\n\nPermission is hereby granted, free of charge, to any person obtaining a copy\nof this software and associated documentation files (the "Software"), to deal\nin the Software without restriction, including without limitation the rights\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\ncopies of the Software, and to permit persons to whom the Software is\nfurnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all\ncopies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\nSOFTWARE.'

MIT_YS_IRTM_TEXT = 'MIT License\n\nCopyright (c) 2019 Mike Causer\n\nPermission is hereby granted, free of charge, to any person obtaining a copy\nof this software and associated documentation files (the "Software"), to deal\nin the Software without restriction, including without limitation the rights\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\ncopies of the Software, and to permit persons to whom the Software is\nfurnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all\ncopies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\nSOFTWARE.'

CC_BY_SA_3_0_TEXT = 'Creative Commons Legal Code\n\nAttribution-ShareAlike 3.0 Unported\n\n    CREATIVE COMMONS CORPORATION IS NOT A LAW FIRM AND DOES NOT PROVIDE\n    LEGAL SERVICES. DISTRIBUTION OF THIS LICENSE DOES NOT CREATE AN\n    ATTORNEY-CLIENT RELATIONSHIP. CREATIVE COMMONS PROVIDES THIS\n    INFORMATION ON AN "AS-IS" BASIS. CREATIVE COMMONS MAKES NO WARRANTIES\n    REGARDING THE INFORMATION PROVIDED, AND DISCLAIMS LIABILITY FOR\n    DAMAGES RESULTING FROM ITS USE.\n\nLicense\n\nTHE WORK (AS DEFINED BELOW) IS PROVIDED UNDER THE TERMS OF THIS CREATIVE\nCOMMONS PUBLIC LICENSE ("CCPL" OR "LICENSE"). THE WORK IS PROTECTED BY\nCOPYRIGHT AND/OR OTHER APPLICABLE LAW. ANY USE OF THE WORK OTHER THAN AS\nAUTHORIZED UNDER THIS LICENSE OR COPYRIGHT LAW IS PROHIBITED.\n\nBY EXERCISING ANY RIGHTS TO THE WORK PROVIDED HERE, YOU ACCEPT AND AGREE\nTO BE BOUND BY THE TERMS OF THIS LICENSE. TO THE EXTENT THIS LICENSE MAY\nBE CONSIDERED TO BE A CONTRACT, THE LICENSOR GRANTS YOU THE RIGHTS\nCONTAINED HERE IN CONSIDERATION OF YOUR ACCEPTANCE OF SUCH TERMS AND\nCONDITIONS.\n\n1. Definitions\n\n a. "Adaptation" means a work based upon the Work, or upon the Work and\n    other pre-existing works, such as a translation, adaptation,\n    derivative work, arrangement of music or other alterations of a\n    literary or artistic work, or phonogram or performance and includes\n    cinematographic adaptations or any other form in which the Work may be\n    recast, transformed, or adapted including in any form recognizably\n    derived from the original, except that a work that constitutes a\n    Collection will not be considered an Adaptation for the purpose of\n    this License. For the avoidance of doubt, where the Work is a musical\n    work, performance or phonogram, the synchronization of the Work in\n    timed-relation with a moving image ("synching") will be considered an\n    Adaptation for the purpose of this License.\n b. "Collection" means a collection of literary or artistic works, such as\n    encyclopedias and anthologies, or performances, phonograms or\n    broadcasts, or other works or subject matter other than works listed\n    in Section 1(f) below, which, by reason of the selection and\n    arrangement of their contents, constitute intellectual creations, in\n    which the Work is included in its entirety in unmodified form along\n    with one or more other contributions, each constituting separate and\n    independent works in themselves, which together are assembled into a\n    collective whole. A work that constitutes a Collection will not be\n    considered an Adaptation (as defined below) for the purposes of this\n    License.\n c. "Creative Commons Compatible License" means a license that is listed\n    at https://creativecommons.org/compatiblelicenses that has been\n    approved by Creative Commons as being essentially equivalent to this\n    License, including, at a minimum, because that license: (i) contains\n    terms that have the same purpose, meaning and effect as the License\n    Elements of this License; and, (ii) explicitly permits the relicensing\n    of adaptations of works made available under that license under this\n    License or a Creative Commons jurisdiction license with the same\n    License Elements as this License.\n d. "Distribute" means to make available to the public the original and\n    copies of the Work or Adaptation, as appropriate, through sale or\n    other transfer of ownership.\n e. "License Elements" means the following high-level license attributes\n    as selected by Licensor and indicated in the title of this License:\n    Attribution, ShareAlike.\n f. "Licensor" means the individual, individuals, entity or entities that\n    offer(s) the Work under the terms of this License.\n g. "Original Author" means, in the case of a literary or artistic work,\n    the individual, individuals, entity or entities who created the Work\n    or if no individual or entity can be identified, the publisher; and in\n    addition (i) in the case of a performance the actors, singers,\n    musicians, dancers, and other persons who act, sing, deliver, declaim,\n    play in, interpret or otherwise perform literary or artistic works or\n    expressions of folklore; (ii) in the case of a phonogram the producer\n    being the person or legal entity who first fixes the sounds of a\n    performance or other sounds; and, (iii) in the case of broadcasts, the\n    organization that transmits the broadcast.\n h. "Work" means the literary and/or artistic work offered under the terms\n    of this License including without limitation any production in the\n    literary, scientific and artistic domain, whatever may be the mode or\n    form of its expression including digital form, such as a book,\n    pamphlet and other writing; a lecture, address, sermon or other work\n    of the same nature; a dramatic or dramatico-musical work; a\n    choreographic work or entertainment in dumb show; a musical\n    composition with or without words; a cinematographic work to which are\n    assimilated works expressed by a process analogous to cinematography;\n    a work of drawing, painting, architecture, sculpture, engraving or\n    lithography; a photographic work to which are assimilated works\n    expressed by a process analogous to photography; a work of applied\n    art; an illustration, map, plan, sketch or three-dimensional work\n    relative to geography, topography, architecture or science; a\n    performance; a broadcast; a phonogram; a compilation of data to the\n    extent it is protected as a copyrightable work; or a work performed by\n    a variety or circus performer to the extent it is not otherwise\n    considered a literary or artistic work.\n i. "You" means an individual or entity exercising rights under this\n    License who has not previously violated the terms of this License with\n    respect to the Work, or who has received express permission from the\n    Licensor to exercise rights under this License despite a previous\n    violation.\n j. "Publicly Perform" means to perform public recitations of the Work and\n    to communicate to the public those public recitations, by any means or\n    process, including by wire or wireless means or public digital\n    performances; to make available to the public Works in such a way that\n    members of the public may access these Works from a place and at a\n    place individually chosen by them; to perform the Work to the public\n    by any means or process and the communication to the public of the\n    performances of the Work, including by public digital performance; to\n    broadcast and rebroadcast the Work by any means including signs,\n    sounds or images.\n k. "Reproduce" means to make copies of the Work by any means including\n    without limitation by sound or visual recordings and the right of\n    fixation and reproducing fixations of the Work, including storage of a\n    protected performance or phonogram in digital form or other electronic\n    medium.\n\n2. Fair Dealing Rights. Nothing in this License is intended to reduce,\nlimit, or restrict any uses free from copyright or rights arising from\nlimitations or exceptions that are provided for in connection with the\ncopyright protection under copyright law or other applicable laws.\n\n3. License Grant. Subject to the terms and conditions of this License,\nLicensor hereby grants You a worldwide, royalty-free, non-exclusive,\nperpetual (for the duration of the applicable copyright) license to\nexercise the rights in the Work as stated below:\n\n a. to Reproduce the Work, to incorporate the Work into one or more\n    Collections, and to Reproduce the Work as incorporated in the\n    Collections;\n b. to create and Reproduce Adaptations provided that any such Adaptation,\n    including any translation in any medium, takes reasonable steps to\n    clearly label, demarcate or otherwise identify that changes were made\n    to the original Work. For example, a translation could be marked "The\n    original work was translated from English to Spanish," or a\n    modification could indicate "The original work has been modified.";\n c. to Distribute and Publicly Perform the Work including as incorporated\n    in Collections; and,\n d. to Distribute and Publicly Perform Adaptations.\n e. For the avoidance of doubt:\n\n     i. Non-waivable Compulsory License Schemes. In those jurisdictions in\n        which the right to collect royalties through any statutory or\n        compulsory licensing scheme cannot be waived, the Licensor\n        reserves the exclusive right to collect such royalties for any\n        exercise by You of the rights granted under this License;\n    ii. Waivable Compulsory License Schemes. In those jurisdictions in\n        which the right to collect royalties through any statutory or\n        compulsory licensing scheme can be waived, the Licensor waives the\n        exclusive right to collect such royalties for any exercise by You\n        of the rights granted under this License; and,\n   iii. Voluntary License Schemes. The Licensor waives the right to\n        collect royalties, whether individually or, in the event that the\n        Licensor is a member of a collecting society that administers\n        voluntary licensing schemes, via that society, from any exercise\n        by You of the rights granted under this License.\n\nThe above rights may be exercised in all media and formats whether now\nknown or hereafter devised. The above rights include the right to make\nsuch modifications as are technically necessary to exercise the rights in\nother media and formats. Subject to Section 8(f), all rights not expressly\ngranted by Licensor are hereby reserved.\n\n4. Restrictions. The license granted in Section 3 above is expressly made\nsubject to and limited by the following restrictions:\n\n a. You may Distribute or Publicly Perform the Work only under the terms\n    of this License. You must include a copy of, or the Uniform Resource\n    Identifier (URI) for, this License with every copy of the Work You\n    Distribute or Publicly Perform. You may not offer or impose any terms\n    on the Work that restrict the terms of this License or the ability of\n    the recipient of the Work to exercise the rights granted to that\n    recipient under the terms of the License. You may not sublicense the\n    Work. You must keep intact all notices that refer to this License and\n    to the disclaimer of warranties with every copy of the Work You\n    Distribute or Publicly Perform. When You Distribute or Publicly\n    Perform the Work, You may not impose any effective technological\n    measures on the Work that restrict the ability of a recipient of the\n    Work from You to exercise the rights granted to that recipient under\n    the terms of the License. This Section 4(a) applies to the Work as\n    incorporated in a Collection, but this does not require the Collection\n    apart from the Work itself to be made subject to the terms of this\n    License. If You create a Collection, upon notice from any Licensor You\n    must, to the extent practicable, remove from the Collection any credit\n    as required by Section 4(c), as requested. If You create an\n    Adaptation, upon notice from any Licensor You must, to the extent\n    practicable, remove from the Adaptation any credit as required by\n    Section 4(c), as requested.\n b. You may Distribute or Publicly Perform an Adaptation only under the\n    terms of: (i) this License; (ii) a later version of this License with\n    the same License Elements as this License; (iii) a Creative Commons\n    jurisdiction license (either this or a later license version) that\n    contains the same License Elements as this License (e.g.,\n    Attribution-ShareAlike 3.0 US)); (iv) a Creative Commons Compatible\n    License. If you license the Adaptation under one of the licenses\n    mentioned in (iv), you must comply with the terms of that license. If\n    you license the Adaptation under the terms of any of the licenses\n    mentioned in (i), (ii) or (iii) (the "Applicable License"), you must\n    comply with the terms of the Applicable License generally and the\n    following provisions: (I) You must include a copy of, or the URI for,\n    the Applicable License with every copy of each Adaptation You\n    Distribute or Publicly Perform; (II) You may not offer or impose any\n    terms on the Adaptation that restrict the terms of the Applicable\n    License or the ability of the recipient of the Adaptation to exercise\n    the rights granted to that recipient under the terms of the Applicable\n    License; (III) You must keep intact all notices that refer to the\n    Applicable License and to the disclaimer of warranties with every copy\n    of the Work as included in the Adaptation You Distribute or Publicly\n    Perform; (IV) when You Distribute or Publicly Perform the Adaptation,\n    You may not impose any effective technological measures on the\n    Adaptation that restrict the ability of a recipient of the Adaptation\n    from You to exercise the rights granted to that recipient under the\n    terms of the Applicable License. This Section 4(b) applies to the\n    Adaptation as incorporated in a Collection, but this does not require\n    the Collection apart from the Adaptation itself to be made subject to\n    the terms of the Applicable License.\n c. If You Distribute, or Publicly Perform the Work or any Adaptations or\n    Collections, You must, unless a request has been made pursuant to\n    Section 4(a), keep intact all copyright notices for the Work and\n    provide, reasonable to the medium or means You are utilizing: (i) the\n    name of the Original Author (or pseudonym, if applicable) if supplied,\n    and/or if the Original Author and/or Licensor designate another party\n    or parties (e.g., a sponsor institute, publishing entity, journal) for\n    attribution ("Attribution Parties") in Licensor\'s copyright notice,\n    terms of service or by other reasonable means, the name of such party\n    or parties; (ii) the title of the Work if supplied; (iii) to the\n    extent reasonably practicable, the URI, if any, that Licensor\n    specifies to be associated with the Work, unless such URI does not\n    refer to the copyright notice or licensing information for the Work;\n    and (iv) , consistent with Ssection 3(b), in the case of an\n    Adaptation, a credit identifying the use of the Work in the Adaptation\n    (e.g., "French translation of the Work by Original Author," or\n    "Screenplay based on original Work by Original Author"). The credit\n    required by this Section 4(c) may be implemented in any reasonable\n    manner; provided, however, that in the case of a Adaptation or\n    Collection, at a minimum such credit will appear, if a credit for all\n    contributing authors of the Adaptation or Collection appears, then as\n    part of these credits and in a manner at least as prominent as the\n    credits for the other contributing authors. For the avoidance of\n    doubt, You may only use the credit required by this Section for the\n    purpose of attribution in the manner set out above and, by exercising\n    Your rights under this License, You may not implicitly or explicitly\n    assert or imply any connection with, sponsorship or endorsement by the\n    Original Author, Licensor and/or Attribution Parties, as appropriate,\n    of You or Your use of the Work, without the separate, express prior\n    written permission of the Original Author, Licensor and/or Attribution\n    Parties.\n d. Except as otherwise agreed in writing by the Licensor or as may be\n    otherwise permitted by applicable law, if You Reproduce, Distribute or\n    Publicly Perform the Work either by itself or as part of any\n    Adaptations or Collections, You must not distort, mutilate, modify or\n    take other derogatory action in relation to the Work which would be\n    prejudicial to the Original Author\'s honor or reputation. Licensor\n    agrees that in those jurisdictions (e.g. Japan), in which any exercise\n    of the right granted in Section 3(b) of this License (the right to\n    make Adaptations) would be deemed to be a distortion, mutilation,\n    modification or other derogatory action prejudicial to the Original\n    Author\'s honor and reputation, the Licensor will waive or not assert,\n    as appropriate, this Section, to the fullest extent permitted by the\n    applicable national law, to enable You to reasonably exercise Your\n    right under Section 3(b) of this License (right to make Adaptations)\n    but not otherwise.\n\n5. Representations, Warranties and Disclaimer\n\nUNLESS OTHERWISE MUTUALLY AGREED TO BY THE PARTIES IN WRITING, LICENSOR\nOFFERS THE WORK AS-IS AND MAKES NO REPRESENTATIONS OR WARRANTIES OF ANY\nKIND CONCERNING THE WORK, EXPRESS, IMPLIED, STATUTORY OR OTHERWISE,\nINCLUDING, WITHOUT LIMITATION, WARRANTIES OF TITLE, MERCHANTIBILITY,\nFITNESS FOR A PARTICULAR PURPOSE, NONINFRINGEMENT, OR THE ABSENCE OF\nLATENT OR OTHER DEFECTS, ACCURACY, OR THE PRESENCE OF ABSENCE OF ERRORS,\nWHETHER OR NOT DISCOVERABLE. SOME JURISDICTIONS DO NOT ALLOW THE EXCLUSION\nOF IMPLIED WARRANTIES, SO SUCH EXCLUSION MAY NOT APPLY TO YOU.\n\n6. Limitation on Liability. EXCEPT TO THE EXTENT REQUIRED BY APPLICABLE\nLAW, IN NO EVENT WILL LICENSOR BE LIABLE TO YOU ON ANY LEGAL THEORY FOR\nANY SPECIAL, INCIDENTAL, CONSEQUENTIAL, PUNITIVE OR EXEMPLARY DAMAGES\nARISING OUT OF THIS LICENSE OR THE USE OF THE WORK, EVEN IF LICENSOR HAS\nBEEN ADVISED OF THE POSSIBILITY OF SUCH DAMAGES.\n\n7. Termination\n\n a. This License and the rights granted hereunder will terminate\n    automatically upon any breach by You of the terms of this License.\n    Individuals or entities who have received Adaptations or Collections\n    from You under this License, however, will not have their licenses\n    terminated provided such individuals or entities remain in full\n    compliance with those licenses. Sections 1, 2, 5, 6, 7, and 8 will\n    survive any termination of this License.\n b. Subject to the above terms and conditions, the license granted here is\n    perpetual (for the duration of the applicable copyright in the Work).\n    Notwithstanding the above, Licensor reserves the right to release the\n    Work under different license terms or to stop distributing the Work at\n    any time; provided, however that any such election will not serve to\n    withdraw this License (or any other license that has been, or is\n    required to be, granted under the terms of this License), and this\n    License will continue in full force and effect unless terminated as\n    stated above.\n\n8. Miscellaneous\n\n a. Each time You Distribute or Publicly Perform the Work or a Collection,\n    the Licensor offers to the recipient a license to the Work on the same\n    terms and conditions as the license granted to You under this License.\n b. Each time You Distribute or Publicly Perform an Adaptation, Licensor\n    offers to the recipient a license to the original Work on the same\n    terms and conditions as the license granted to You under this License.\n c. If any provision of this License is invalid or unenforceable under\n    applicable law, it shall not affect the validity or enforceability of\n    the remainder of the terms of this License, and without further action\n    by the parties to this agreement, such provision shall be reformed to\n    the minimum extent necessary to make such provision valid and\n    enforceable.\n d. No term or provision of this License shall be deemed waived and no\n    breach consented to unless such waiver or consent shall be in writing\n    and signed by the party to be charged with such waiver or consent.\n e. This License constitutes the entire agreement between the parties with\n    respect to the Work licensed here. There are no understandings,\n    agreements or representations with respect to the Work not specified\n    here. Licensor shall not be bound by any additional provisions that\n    may appear in any communication from You. This License may not be\n    modified without the mutual written agreement of the Licensor and You.\n f. The rights granted under, and the subject matter referenced, in this\n    License were drafted utilizing the terminology of the Berne Convention\n    for the Protection of Literary and Artistic Works (as amended on\n    September 28, 1979), the Rome Convention of 1961, the WIPO Copyright\n    Treaty of 1996, the WIPO Performances and Phonograms Treaty of 1996\n    and the Universal Copyright Convention (as revised on July 24, 1971).\n    These rights and subject matter take effect in the relevant\n    jurisdiction in which the License terms are sought to be enforced\n    according to the corresponding provisions of the implementation of\n    those treaty provisions in the applicable national law. If the\n    standard suite of rights granted under applicable copyright law\n    includes additional rights not granted under this License, such\n    additional rights are deemed to be included in the License; this\n    License is not intended to restrict the license of any rights under\n    applicable law.\n\n\nCreative Commons Notice\n\n    Creative Commons is not a party to this License, and makes no warranty\n    whatsoever in connection with the Work. Creative Commons will not be\n    liable to You or any party on any legal theory for any damages\n    whatsoever, including without limitation any general, special,\n    incidental or consequential damages arising in connection to this\n    license. Notwithstanding the foregoing two (2) sentences, if Creative\n    Commons has expressly identified itself as the Licensor hereunder, it\n    shall have all rights and obligations of Licensor.\n\n    Except for the limited purpose of indicating to the public that the\n    Work is licensed under the CCPL, Creative Commons does not authorize\n    the use by either party of the trademark "Creative Commons" or any\n    related trademark or logo of Creative Commons without the prior\n    written consent of Creative Commons. Any permitted use will be in\n    compliance with Creative Commons\' then-current trademark usage\n    guidelines, as may be published on its website or otherwise made\n    available upon request from time to time. For the avoidance of doubt,\n    this trademark restriction does not form part of the License.\n\n    Creative Commons may be contacted at https://creativecommons.org/.'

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

DOCUMENT_TEXTS: dict[str, str] = {
    "apache_2_0": APACHE_2_0_TEXT,
    "bsd_3_protobuf": BSD_3_PROTOBUF_TEXT,
    "mit_usb_serial": MIT_USB_SERIAL_TEXT,
    "mit_ys_irtm": MIT_YS_IRTM_TEXT,
    "cc_by_sa_usb_ir_toy": USB_IR_TOY_NOTICE_TEXT,
    "cc_by_sa_pyirtoy": PYIRTOY_NOTICE_TEXT,
}

TEXT_SOURCES: dict[str, str] = {
    "Apache-2.0": APACHE_2_0_HTTPS_URL,
    "BSD-3-Clause": "https://raw.githubusercontent.com/protocolbuffers/protobuf/v3.21.12/LICENSE",
    "MIT (usb-serial-for-android)": USB_SERIAL_MIT_URL,
    "MIT (micropython-ys-irtm)": YS_IRTM_MIT_URL,
    "CC-BY-SA-3.0": CC_BY_SA_3_0_URL,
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
) -> tuple[str, str, str]:
    override = ARTIFACT_OVERRIDES.get((group, module), {})
    if "license" in override and "document" in override:
        return override["license"], override.get("licenseUrl", ""), override["document"]

    for lic_name, lic_url in pom_licenses:
        combined = f"{lic_name} {lic_url}".lower()
        if "bsd-3" in combined or "bsd 3" in combined:
            return "BSD-3-Clause", lic_url or BSD_3_URL, "bsd_3_protobuf"
        if "apache" in combined:
            return "Apache-2.0", override.get("licenseUrl") or lic_url or APACHE_2_0_URL, "apache_2_0"

    # Known Apache-2.0 ecosystems whose older POMs omit <licenses>.
    if (
        group.startswith("androidx.")
        or group.startswith("org.jetbrains.")
        or group in {"org.jetbrains", "org.jspecify", "com.google.guava", "io.insert-koin", "co.touchlab"}
    ):
        return "Apache-2.0", override.get("licenseUrl", APACHE_2_0_URL), "apache_2_0"

    raise ValueError(f"Unable to determine license for {group}:{module} (POM licenses: {pom_licenses!r})")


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

    def register_document(doc_key: str) -> str:
        text = DOCUMENT_TEXTS[doc_key]
        digest = sha256_text(text)
        documents[digest] = text
        return digest

    for item, debug_only in combined:
        group = item["group"]
        module = item["module"]
        version = item["version"]
        coord = f"{group}:{module}:{version}"
        pom_name, pom_licenses = read_pom_metadata(group, module, version, resolved_cache)
        override = ARTIFACT_OVERRIDES.get((group, module), {})
        name = override.get("name") or pom_name or f"{group}:{module}"
        lic_spdx, lic_url, doc_key = normalize_license(group, module, pom_licenses)
        doc_hash = register_document(doc_key)
        libraries.append({
            "id": coord,
            "name": name,
            "version": version,
            "license": lic_spdx,
            "licenseUrl": lic_url,
            "debugOnly": debug_only,
            "documents": [doc_hash],
        })

    for ref in PROTOCOL_REFERENCE_ENTRIES:
        doc_hash = register_document(ref["document_key"])
        libraries.append({
            "id": ref["id"],
            "name": ref["name"],
            "version": ref["version"],
            "license": ref["license"],
            "licenseUrl": ref["licenseUrl"],
            "debugOnly": ref["debugOnly"],
            "documents": [doc_hash],
        })

    libraries.sort(key=lambda entry: (entry["name"].lower(), entry["id"]))
    ordered_documents = {k: documents[k] for k in sorted(documents.keys())}
    return {
        "libraries": libraries,
        "documents": ordered_documents,
        "textSources": TEXT_SOURCES,
    }


def _parse_version_tuple(version: str) -> tuple[int, ...]:
    parts = re.findall(r"\d+", version.split("-", 1)[0])
    return tuple(int(p) for p in parts) if parts else (0,)


def _extract_declared_runtime_dependencies(repo_root: Path) -> list[tuple[str, str, str, bool]]:
    """Extract direct versioned runtime/debugImplementation dependencies from module build.gradle.kts files."""
    declared: dict[tuple[str, str], tuple[str, bool]] = {}
    val_re = re.compile(r'val\s+(\w+)\s*=\s*"([^"]+)"')
    dep_re = re.compile(r'\b(implementation|api|debugImplementation)\s*\(\s*"([^":]+):([^":]+):([^"]+)"\s*\)')

    for gradle_file in sorted(repo_root.glob("*/build.gradle.kts")):
        text = gradle_file.read_text(encoding="utf-8")
        variables = dict(val_re.findall(text))
        for scope, group, module, raw_version in dep_re.findall(text):
            version = raw_version
            for var_name, var_value in variables.items():
                version = version.replace(f"${{{var_name}}}", var_value).replace(f"${var_name}", var_value)
            if "$" in version or module.endswith("-bom"):
                continue
            is_debug_only = scope == "debugImplementation"
            key = (group, module)
            if key not in declared or not is_debug_only:
                declared[key] = (version, is_debug_only if key not in declared else (declared[key][1] and is_debug_only))

    return [(g, m, v, dbg) for (g, m), (v, dbg) in sorted(declared.items())]


def check_catalog(repo_root: Path = ROOT, catalog_path: Path | None = None) -> dict:
    target = catalog_path if catalog_path is not None else (repo_root / "app/src/main/assets/open_source_licenses.json")
    errors: list[dict] = []

    if not target.is_file():
        return {"status": "FAIL", "errors": [{"kind": "missing_catalog", "path": str(target)}]}

    try:
        catalog = json.loads(target.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        return {"status": "FAIL", "errors": [{"kind": "invalid_json", "detail": str(exc)}]}

    libraries = catalog.get("libraries", [])
    documents = catalog.get("documents", {})
    if not isinstance(libraries, list) or not libraries:
        errors.append({"kind": "empty_libraries"})
    if not isinstance(documents, dict) or not documents:
        errors.append({"kind": "empty_documents"})

    seen_ids: set[str] = set()
    used_docs: set[str] = set()
    by_group_module: dict[tuple[str, str], list[dict]] = {}

    for entry in libraries:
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
            doc_text = documents.get(doc_id)
            if not isinstance(doc_text, str) or len(doc_text) <= 500:
                errors.append({"kind": "missing_or_short_document", "id": lib_id, "document": doc_id})

        parts = lib_id.split(":")
        if len(parts) == 3 and parts[0] != "reference":
            by_group_module.setdefault((parts[0], parts[1]), []).append(entry)

    for doc_id, doc_text in documents.items():
        if doc_id not in used_docs:
            errors.append({"kind": "unreferenced_document", "document": doc_id})
        expected_hash = sha256_text(doc_text)
        if doc_id != expected_hash:
            errors.append({"kind": "document_hash_mismatch", "document": doc_id, "expected": expected_hash})

    # Verify deterministic alphabetical ordering.
    expected_order = sorted(libraries, key=lambda e: (e.get("name", "").lower(), e.get("id", "")))
    if [e.get("id") for e in libraries] != [e.get("id") for e in expected_order]:
        errors.append({"kind": "libraries_not_sorted"})

    # Verify every direct runtime dependency declared in module build.gradle.kts files is covered at >= declared version.
    for group, module, declared_ver, debug_only in _extract_declared_runtime_dependencies(repo_root):
        candidates = (
            by_group_module.get((group, module), [])
            + by_group_module.get((group, f"{module}-android"), [])
            + by_group_module.get((group, f"{module}-jvm"), [])
        )
        if not candidates:
            errors.append({
                "kind": "missing_declared_dependency",
                "dependency": f"{group}:{module}:{declared_ver}",
            })
            continue
        matched = any(
            _parse_version_tuple(c["version"]) >= _parse_version_tuple(declared_ver)
            and (debug_only or not c.get("debugOnly", False))
            for c in candidates
        )
        if not matched:
            errors.append({
                "kind": "outdated_or_mismatched_dependency",
                "dependency": f"{group}:{module}:{declared_ver}",
                "catalog_versions": [c["version"] for c in candidates],
            })

    # Verify docs/USB_IR_PROTOCOLS.md references are present.
    for ref in PROTOCOL_REFERENCE_ENTRIES:
        if ref["id"] not in seen_ids:
            errors.append({"kind": "missing_protocol_reference", "id": ref["id"]})

    return {
        "status": "PASS" if not errors else "FAIL",
        "libraries_count": len(libraries),
        "documents_count": len(documents),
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

    report = check_catalog(repo_root, target)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
