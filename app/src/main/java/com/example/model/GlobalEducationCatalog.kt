package com.example.model

data class CountryEducationProfile(
    val countryCode: String,
    val countryName: String,
    val regionDivisionLabel: String,
    val regionsOrStates: List<String>,
    val curricula: List<String>,
    val boardsOrAuthorities: List<String>,
    val educationLevels: List<String>,
    val gradeYears: List<String>,
    val standardizedExams: List<String>,
    val officialPortals: List<String>
)

data class CurriculumReference(
    val name: String,
    val summary: String,
    val commonRegionOrAuthority: String
)

object GlobalEducationCatalog {

    val INTERNATIONAL_CURRICULA: List<CurriculumReference> = listOf(
        CurriculumReference(
            name = "Cambridge IGCSE",
            summary = "International secondary qualification typically taken at ages 14–16 across Cambridge Assessment International Education schools.",
            commonRegionOrAuthority = "Cambridge International (Global)"
        ),
        CurriculumReference(
            name = "Cambridge O Levels",
            summary = "Subject-based international qualification widely taken in Pakistan, Bangladesh, Singapore, Malaysia, and Commonwealth countries.",
            commonRegionOrAuthority = "Cambridge International (CAIE)"
        ),
        CurriculumReference(
            name = "Cambridge A Levels",
            summary = "Pre-university AS & A Level qualification (Grades 12–13 / Year 12–13) recognized globally for university entry.",
            commonRegionOrAuthority = "Cambridge International (CAIE)"
        ),
        CurriculumReference(
            name = "International Baccalaureate (IB)",
            summary = "PYP, MYP, and Diploma Programme (DP) emphasizing inquiry, Extended Essay, TOK, and global standards.",
            commonRegionOrAuthority = "International Baccalaureate Organization (IBO)"
        ),
        CurriculumReference(
            name = "GCSE",
            summary = "UK General Certificate of Secondary Education typically completed at Key Stage 4 (Years 10–11).",
            commonRegionOrAuthority = "England, Wales & Northern Ireland (Ofqual)"
        ),
        CurriculumReference(
            name = "AQA",
            summary = "UK awarding body offering GCSE and A-Level specifications with structured mark schemes.",
            commonRegionOrAuthority = "AQA (United Kingdom)"
        ),
        CurriculumReference(
            name = "Pearson Edexcel",
            summary = "UK and International awarding organization offering GCSE, International GCSE (IGCSE), IAL, and A-Levels.",
            commonRegionOrAuthority = "Pearson Edexcel (UK & Global)"
        ),
        CurriculumReference(
            name = "American Curriculum",
            summary = "K–12 credit-based US school progression across Elementary, Middle, and High School.",
            commonRegionOrAuthority = "U.S. State Departments & International American Schools"
        ),
        CurriculumReference(
            name = "Common Core",
            summary = "U.S. K–12 Mathematics and English Language Arts learning standards.",
            commonRegionOrAuthority = "United States"
        ),
        CurriculumReference(
            name = "AP (Advanced Placement)",
            summary = "College-level high school courses and exams administered by the College Board.",
            commonRegionOrAuthority = "College Board (US & Global)"
        ),
        CurriculumReference(
            name = "CBSE",
            summary = "Central Board of Secondary Education national curriculum in India (NCERT-aligned) from Class 1–12.",
            commonRegionOrAuthority = "CBSE (India & Gulf/International)"
        ),
        CurriculumReference(
            name = "ICSE / ISC",
            summary = "Indian Certificate of Secondary Education (Class 10) and Indian School Certificate (Class 12).",
            commonRegionOrAuthority = "CISCE (India)"
        ),
        CurriculumReference(
            name = "Pakistani Matric & Intermediate",
            summary = "SSC (Class 9–10) and HSSC (Class 11–12: FSc, FA, ICS, I.Com) under Federal and Provincial BISE boards.",
            commonRegionOrAuthority = "FBISE & Provincial BISE Boards (Pakistan)"
        ),
        CurriculumReference(
            name = "National / Regional Curriculum",
            summary = "Official national ministry or regional curriculum for the student's selected country.",
            commonRegionOrAuthority = "Ministry / Department of Education"
        ),
        CurriculumReference(
            name = "University / Higher Education",
            summary = "Undergraduate, postgraduate, or professional college coursework.",
            commonRegionOrAuthority = "Higher Education Institution"
        ),
        CurriculumReference(
            name = "Custom / Self-Study",
            summary = "Flexible self-paced learning tailored to your uploaded books and personal goals.",
            commonRegionOrAuthority = "Independent Learner"
        )
    )

    val CURRICULUM_NAMES: List<String> = INTERNATIONAL_CURRICULA.map { it.name }

    val LEARNING_LEVELS: List<String> = listOf(
        "Beginner / Foundation",
        "Intermediate / Balanced",
        "Advanced / Exam-Focused"
    )

    val COUNTRIES: List<CountryEducationProfile> = listOf(
        CountryEducationProfile(
            countryCode = "PK",
            countryName = "Pakistan",
            regionDivisionLabel = "Province / Territory",
            regionsOrStates = listOf(
                "Khyber Pakhtunkhwa", "Punjab", "Sindh", "Balochistan",
                "Islamabad Capital Territory", "Azad Jammu & Kashmir", "Gilgit-Baltistan"
            ),
            curricula = listOf(
                "Pakistani Matric & Intermediate",
                "Cambridge O Levels",
                "Cambridge A Levels",
                "Cambridge IGCSE",
                "International Baccalaureate (IB)",
                "University / Higher Education"
            ),
            boardsOrAuthorities = PakistanEducationCatalog.BOARDS,
            educationLevels = PakistanEducationCatalog.EDUCATION_LEVELS,
            gradeYears = PakistanEducationCatalog.CLASSES_GRADES,
            standardizedExams = listOf("SSC (Matric)", "HSSC (Intermediate)", "MDCAT", "ECAT", "O/A Levels"),
            officialPortals = listOf("fbise.edu.pk", "biseatd.edu.pk", "bisep.edu.pk", "biselahore.com", "cambridgeinternational.org")
        ),
        CountryEducationProfile(
            countryCode = "IN",
            countryName = "India",
            regionDivisionLabel = "State / Union Territory",
            regionsOrStates = listOf(
                "Delhi NCR", "Maharashtra", "Karnataka", "Tamil Nadu", "Uttar Pradesh",
                "West Bengal", "Gujarat", "Telangana", "Rajasthan", "Kerala", "Other State / UT"
            ),
            curricula = listOf("CBSE", "ICSE / ISC", "National / Regional Curriculum", "Cambridge IGCSE", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf(
                "CBSE (Central Board of Secondary Education)",
                "CISCE (ICSE / ISC)",
                "NIOS (National Institute of Open Schooling)",
                "State Board (Maharashtra / UP / TN / Karnataka / WB / Other)",
                "Cambridge International (IGCSE / A Levels)",
                "IB (International Baccalaureate)",
                "University / Higher Education"
            ),
            educationLevels = listOf("Primary (Class 1–5)", "Middle (Class 6–8)", "Secondary (Class 9–10)", "Senior Secondary (Class 11–12)", "Undergraduate / University", "Competitive Exam Prep"),
            gradeYears = listOf("Class 1", "Class 2", "Class 3", "Class 4", "Class 5", "Class 6", "Class 7", "Class 8", "Class 9", "Class 10", "Class 11", "Class 12", "Undergraduate Year 1–4"),
            standardizedExams = listOf("CBSE Class 10 & 12", "ICSE / ISC", "JEE Main / Advanced", "NEET UG", "CUET"),
            officialPortals = listOf("cbse.gov.in", "cisce.org", "ncert.nic.in", "nta.ac.in")
        ),
        CountryEducationProfile(
            countryCode = "US",
            countryName = "United States",
            regionDivisionLabel = "State",
            regionsOrStates = listOf(
                "California", "Texas", "New York", "Florida", "Illinois", "Massachusetts",
                "Washington", "Virginia", "Pennsylvania", "Georgia", "Other U.S. State"
            ),
            curricula = listOf("American Curriculum", "Common Core", "AP (Advanced Placement)", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf(
                "State Department of Education",
                "College Board (AP / SAT)",
                "ACT",
                "International Baccalaureate (IB)",
                "Accredited University / College"
            ),
            educationLevels = listOf("Elementary School (K–5)", "Middle School (Grades 6–8)", "High School (Grades 9–12)", "AP / Honors Track", "College / University"),
            gradeYears = listOf("Grade 1", "Grade 2", "Grade 3", "Grade 4", "Grade 5", "Grade 6", "Grade 7", "Grade 8", "Grade 9 (Freshman)", "Grade 10 (Sophomore)", "Grade 11 (Junior)", "Grade 12 (Senior)", "Undergraduate"),
            standardizedExams = listOf("AP Exams", "SAT", "ACT", "State Assessments"),
            officialPortals = listOf("ed.gov", "collegeboard.org", "act.org")
        ),
        CountryEducationProfile(
            countryCode = "GB",
            countryName = "United Kingdom",
            regionDivisionLabel = "Nation / Region",
            regionsOrStates = listOf("England", "Scotland", "Wales", "Northern Ireland"),
            curricula = listOf("GCSE", "AQA", "Pearson Edexcel", "Cambridge IGCSE", "Cambridge A Levels", "International Baccalaureate (IB)", "National / Regional Curriculum", "University / Higher Education"),
            boardsOrAuthorities = listOf(
                "AQA", "Pearson Edexcel", "OCR", "WJEC / Eduqas",
                "SQA (Scottish Qualifications Authority)", "CCEA (Northern Ireland)",
                "University / Higher Education"
            ),
            educationLevels = listOf("Primary (KS1–KS2)", "Secondary (KS3: Years 7–9)", "GCSE / National 5 (KS4)", "Sixth Form / A-Levels / Highers", "Undergraduate University"),
            gradeYears = listOf("Year 4", "Year 5", "Year 6", "Year 7", "Year 8", "Year 9", "Year 10", "Year 11 (GCSE)", "Year 12 (AS / Lower 6th)", "Year 13 (A-Level / Upper 6th)", "University"),
            standardizedExams = listOf("GCSE", "A-Levels", "SQA National 5 & Highers", "UCAT / LNAT"),
            officialPortals = listOf("gov.uk/education", "aqa.org.uk", "qualifications.pearson.com", "ocr.org.uk", "sqa.org.uk")
        ),
        CountryEducationProfile(
            countryCode = "CA",
            countryName = "Canada",
            regionDivisionLabel = "Province / Territory",
            regionsOrStates = listOf("Ontario", "British Columbia", "Alberta", "Quebec", "Manitoba", "Saskatchewan", "Nova Scotia", "New Brunswick", "Other Province / Territory"),
            curricula = listOf("National / Regional Curriculum", "AP (Advanced Placement)", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Provincial Ministry of Education (OSSD / BC Dogwood / Alberta Diploma)", "Quebec MEQ / CEGEP", "IB Canada", "College Board AP"),
            educationLevels = listOf("Elementary (Grades 1–6)", "Middle / Junior High (Grades 7–9)", "High School (Grades 10–12)", "CEGEP (Quebec)", "University / College"),
            gradeYears = listOf("Grade 1–6", "Grade 7", "Grade 8", "Grade 9", "Grade 10", "Grade 11", "Grade 12", "CEGEP Year 1–2", "University"),
            standardizedExams = listOf("Provincial Diploma / Literacy Exams", "OSSLT", "AP", "IB"),
            officialPortals = listOf("ontario.ca/education", "gov.bc.ca/education", "alberta.ca/education")
        ),
        CountryEducationProfile(
            countryCode = "AU",
            countryName = "Australia",
            regionDivisionLabel = "State / Territory",
            regionsOrStates = listOf("New South Wales", "Victoria", "Queensland", "Western Australia", "South Australia", "Tasmania", "ACT", "Northern Territory"),
            curricula = listOf("National / Regional Curriculum", "International Baccalaureate (IB)", "Cambridge IGCSE", "University / Higher Education"),
            boardsOrAuthorities = listOf("ACARA (Australian Curriculum)", "NESA (NSW HSC)", "VCAA (Victoria VCE)", "QCAA (Queensland QCE)", "SCSA (WA WACE)", "University"),
            educationLevels = listOf("Primary (Foundation–Year 6)", "Junior Secondary (Years 7–10)", "Senior Secondary (Years 11–12 / ATAR)", "University / TAFE"),
            gradeYears = listOf("Year 1–6", "Year 7", "Year 8", "Year 9", "Year 10", "Year 11", "Year 12 (HSC/VCE/QCE)", "University"),
            standardizedExams = listOf("NAPLAN", "HSC / VCE / QCE / WACE", "ATAR"),
            officialPortals = listOf("australiancurriculum.edu.au", "acara.edu.au", "educationstandards.nsw.edu.au", "vcaa.vic.edu.au")
        ),
        CountryEducationProfile(
            countryCode = "SA",
            countryName = "Saudi Arabia",
            regionDivisionLabel = "Region / Province",
            regionsOrStates = listOf("Riyadh", "Makkah", "Eastern Province", "Madinah", "Asir", "Qassim", "Tabuk", "Other Region"),
            curricula = listOf("National / Regional Curriculum", "American Curriculum", "Cambridge IGCSE", "Cambridge O Levels", "Cambridge A Levels", "International Baccalaureate (IB)", "CBSE"),
            boardsOrAuthorities = listOf("Saudi Ministry of Education (MoE)", "ETEC / Qiyas (Qudrat & Tahsili)", "Cambridge International", "American / Cognia", "IB"),
            educationLevels = listOf("Primary (Grades 1–6)", "Intermediate (Grades 7–9)", "Secondary (Grades 10–12)", "University / Preparatory Year"),
            gradeYears = listOf("Grade 1–6", "Grade 7", "Grade 8", "Grade 9", "Grade 10", "Grade 11", "Grade 12", "University"),
            standardizedExams = listOf("Qudrat (GAT)", "Tahsili (SAAT)", "IGCSE / A-Levels", "AP / SAT"),
            officialPortals = listOf("moe.gov.sa", "etec.gov.sa")
        ),
        CountryEducationProfile(
            countryCode = "AE",
            countryName = "United Arab Emirates",
            regionDivisionLabel = "Emirate",
            regionsOrStates = listOf("Dubai", "Abu Dhabi", "Sharjah", "Ajman", "Ras Al Khaimah", "Fujairah", "Umm Al Quwain"),
            curricula = listOf("National / Regional Curriculum", "Cambridge IGCSE", "Cambridge A Levels", "Pearson Edexcel", "American Curriculum", "AP (Advanced Placement)", "International Baccalaureate (IB)", "CBSE"),
            boardsOrAuthorities = listOf("UAE Ministry of Education", "KHDA (Dubai)", "ADEK (Abu Dhabi)", "SPEA (Sharjah)", "Cambridge / Edexcel / IB / CBSE"),
            educationLevels = listOf("Cycle 1 (Grades 1–4)", "Cycle 2 (Grades 5–8)", "Cycle 3 (Grades 9–12)", "Sixth Form / University"),
            gradeYears = listOf("Grade 1–5", "Grade 6", "Grade 7", "Grade 8", "Grade 9", "Grade 10", "Grade 11", "Grade 12", "Year 10–13 (UK)", "University"),
            standardizedExams = listOf("EmSAT", "IGCSE / GCSE / A-Levels", "IB Diploma", "AP / SAT", "CBSE Boards"),
            officialPortals = listOf("moe.gov.ae", "khda.gov.ae", "adek.gov.ae")
        ),
        CountryEducationProfile(
            countryCode = "TR",
            countryName = "Turkey",
            regionDivisionLabel = "Province / Region",
            regionsOrStates = listOf("Istanbul", "Ankara", "Izmir", "Bursa", "Antalya", "Konya", "Adana", "Other Province"),
            curricula = listOf("National / Regional Curriculum", "International Baccalaureate (IB)", "AP (Advanced Placement)", "University / Higher Education"),
            boardsOrAuthorities = listOf("MEB (Ministry of National Education)", "ÖSYM (Higher Education Exams)", "IB / AP Schools"),
            educationLevels = listOf("İlkokul (Grades 1–4)", "Ortaokul (Grades 5–8)", "Lise / High School (Grades 9–12)", "University (YKS Prep & Undergraduate)"),
            gradeYears = listOf("Grade 1–4", "Grade 5–8", "Grade 9", "Grade 10", "Grade 11", "Grade 12", "University"),
            standardizedExams = listOf("LGS", "YKS (TYT & AYT)", "YDS"),
            officialPortals = listOf("meb.gov.tr", "osym.gov.tr")
        ),
        CountryEducationProfile(
            countryCode = "DE",
            countryName = "Germany",
            regionDivisionLabel = "Federal State (Bundesland)",
            regionsOrStates = listOf("Bavaria", "North Rhine-Westphalia", "Baden-Württemberg", "Berlin", "Hesse", "Lower Saxony", "Saxony", "Hamburg", "Other Bundesland"),
            curricula = listOf("National / Regional Curriculum", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("State Ministry of Culture / KMK", "Abitur Examination Authority", "Gymnasium / Realschule / Gesamtschule", "University / Studienkolleg"),
            educationLevels = listOf("Grundschule (Grades 1–4)", "Sekundarstufe I (Grades 5–10)", "Sekundarstufe II / Oberstufe (Abitur)", "University / Hochschule"),
            gradeYears = listOf("Klasse 1–4", "Klasse 5–8", "Klasse 9", "Klasse 10 (Mittlere Reife)", "Klasse 11", "Klasse 12 / 13 (Abitur)", "University"),
            standardizedExams = listOf("Mittlerer Schulabschluss", "Abitur", "TestAS"),
            officialPortals = listOf("kmk.org", "hochschulkompass.de")
        ),
        CountryEducationProfile(
            countryCode = "FR",
            countryName = "France",
            regionDivisionLabel = "Region / Académie",
            regionsOrStates = listOf("Île-de-France (Paris)", "Auvergne-Rhône-Alpes", "Nouvelle-Aquitaine", "Occitanie", "Provence-Alpes-Côte d'Azur", "Hauts-de-France", "Other Académie"),
            curricula = listOf("National / Regional Curriculum", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Ministère de l'Éducation nationale", "Baccalauréat / Académie Board", "Université / Classes Préparatoires"),
            educationLevels = listOf("École Élémentaire (CP–CM2)", "Collège (6e–3e / Brevet)", "Lycée (Seconde–Terminale / Bac)", "Enseignement Supérieur"),
            gradeYears = listOf("6ème", "5ème", "4ème", "3ème (Brevet)", "Seconde", "Première", "Terminale (Baccalauréat)", "Licence / Master"),
            standardizedExams = listOf("Diplôme National du Brevet", "Baccalauréat (Général / Techno)"),
            officialPortals = listOf("education.gouv.fr", "eduscol.education.fr")
        ),
        CountryEducationProfile(
            countryCode = "CN",
            countryName = "China",
            regionDivisionLabel = "Province / Municipality",
            regionsOrStates = listOf("Beijing", "Shanghai", "Guangdong", "Jiangsu", "Zhejiang", "Sichuan", "Hubei", "Shandong", "Other Province / Region"),
            curricula = listOf("National / Regional Curriculum", "Cambridge A Levels", "AP (Advanced Placement)", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Ministry of Education (MOE China)", "Provincial Education Examinations Authority", "International School Curricula (A-Level/AP/IB)"),
            educationLevels = listOf("Primary School (Grades 1–6)", "Junior Middle School (Grades 7–9)", "Senior High School (Grades 10–12)", "University / Undergraduate"),
            gradeYears = listOf("Grade 1–6", "Grade 7", "Grade 8", "Grade 9 (Zhongkao)", "Grade 10", "Grade 11", "Grade 12 (Gaokao)", "University"),
            standardizedExams = listOf("Zhongkao", "Gaokao", "CET-4 / CET-6", "A-Level / AP / IB"),
            officialPortals = listOf("moe.gov.cn", "neea.edu.cn")
        ),
        CountryEducationProfile(
            countryCode = "JP",
            countryName = "Japan",
            regionDivisionLabel = "Prefecture",
            regionsOrStates = listOf("Tokyo", "Osaka", "Kanagawa", "Aichi", "Kyoto", "Hokkaido", "Fukuoka", "Other Prefecture"),
            curricula = listOf("National / Regional Curriculum", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("MEXT (Ministry of Education, Culture, Sports, Science and Technology)", "NCUEE (Common Test)", "Prefectural Board of Education"),
            educationLevels = listOf("Elementary (Grades 1–6)", "Junior High (Grades 7–9)", "Senior High (Grades 10–12)", "University"),
            gradeYears = listOf("Elementary 1–6", "Junior High 1–3", "High School 1", "High School 2", "High School 3", "University"),
            standardizedExams = listOf("High School Entrance", "Common Test for University Admissions", "JLPT / EIKEN"),
            officialPortals = listOf("mext.go.jp", "dnc.ac.jp")
        ),
        CountryEducationProfile(
            countryCode = "KR",
            countryName = "South Korea",
            regionDivisionLabel = "Province / Metropolitan City",
            regionsOrStates = listOf("Seoul", "Gyeonggi", "Busan", "Incheon", "Daegu", "Daejeon", "Gwangju", "Other Province"),
            curricula = listOf("National / Regional Curriculum", "International Baccalaureate (IB)", "AP (Advanced Placement)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Ministry of Education (Korea)", "KICE (Suneung / CSAT)", "Metropolitan / Provincial Office of Education"),
            educationLevels = listOf("Elementary (Grades 1–6)", "Middle School (Grades 7–9)", "High School (Grades 10–12)", "University"),
            gradeYears = listOf("Elementary 1–6", "Middle 1–3", "High School 1", "High School 2", "High School 3 (CSAT)", "University"),
            standardizedExams = listOf("CSAT (Suneung)", "National Assessment of Educational Achievement"),
            officialPortals = listOf("moe.go.kr", "kice.re.kr")
        ),
        CountryEducationProfile(
            countryCode = "BD",
            countryName = "Bangladesh",
            regionDivisionLabel = "Division / Board",
            regionsOrStates = listOf("Dhaka", "Chattogram", "Rajshahi", "Khulna", "Sylhet", "Barishal", "Rangpur", "Mymensingh", "Cumilla", "Dinajpur"),
            curricula = listOf("National / Regional Curriculum", "Cambridge O Levels", "Cambridge A Levels", "Pearson Edexcel", "University / Higher Education"),
            boardsOrAuthorities = listOf("NCTB / Intermediate & Secondary Education Boards", "Dhaka Board", "Chattogram Board", "Bangladesh Madrasah Board", "Cambridge / Edexcel English Medium"),
            educationLevels = listOf("Primary (Class 1–5)", "Junior Secondary (Class 6–8)", "SSC (Class 9–10)", "HSC (Class 11–12)", "O / A Levels", "University"),
            gradeYears = listOf("Class 1–5", "Class 6–8", "Class 9", "Class 10 (SSC)", "Class 11", "Class 12 (HSC)", "University"),
            standardizedExams = listOf("SSC", "HSC", "Cambridge O/A Levels", "University Admission"),
            officialPortals = listOf("nctb.gov.bd", "educationboard.gov.bd", "educationboardresults.gov.bd")
        ),
        CountryEducationProfile(
            countryCode = "NP",
            countryName = "Nepal",
            regionDivisionLabel = "Province",
            regionsOrStates = listOf("Bagmati", "Koshi", "Madhesh", "Gandaki", "Lumbini", "Karnali", "Sudurpashchim"),
            curricula = listOf("National / Regional Curriculum", "Cambridge A Levels", "CBSE", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("NEB (National Examinations Board)", "CDC Nepal", "CTEVT", "Tribhuvan / Kathmandu University", "Cambridge A-Levels"),
            educationLevels = listOf("Basic (Grades 1–8)", "Secondary SEE (Grades 9–10)", "Higher Secondary NEB (Grades 11–12)", "Bachelor / University"),
            gradeYears = listOf("Grade 1–8", "Grade 9", "Grade 10 (SEE)", "Grade 11", "Grade 12 (+2 NEB)", "University"),
            standardizedExams = listOf("SEE (Grade 10)", "NEB Grade 12", "IOE / CEE Entrance"),
            officialPortals = listOf("neb.gov.np", "moecdc.gov.np")
        ),
        CountryEducationProfile(
            countryCode = "MY",
            countryName = "Malaysia",
            regionDivisionLabel = "State / Federal Territory",
            regionsOrStates = listOf("Kuala Lumpur", "Selangor", "Penang", "Johor", "Perak", "Sabah", "Sarawak", "Pahang", "Other State"),
            curricula = listOf("National / Regional Curriculum", "Cambridge IGCSE", "Cambridge A Levels", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Ministry of Education Malaysia (KPM)", "Lembaga Peperiksaan (SPM)", "MPM (STPM / MUET)", "Cambridge IGCSE / UEC"),
            educationLevels = listOf("Primary (Standard 1–6 / KSSR)", "Lower Secondary (Form 1–3 / KSSM)", "Upper Secondary (Form 4–5 / SPM)", "Pre-University (STPM / Matriculation / A-Level)", "University"),
            gradeYears = listOf("Standard 1–6", "Form 1–3", "Form 4", "Form 5 (SPM)", "Form 6 (STPM) / Pre-U", "University"),
            standardizedExams = listOf("SPM", "STPM", "MUET", "IGCSE"),
            officialPortals = listOf("moe.gov.my", "lp.moe.gov.my", "mpm.edu.my")
        ),
        CountryEducationProfile(
            countryCode = "ID",
            countryName = "Indonesia",
            regionDivisionLabel = "Province",
            regionsOrStates = listOf("DKI Jakarta", "West Java", "Central Java", "East Java", "Banten", "North Sumatra", "Bali", "South Sulawesi", "Other Province"),
            curricula = listOf("National / Regional Curriculum", "Cambridge IGCSE", "Cambridge A Levels", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Kemendikbudristek (Kurikulum Merdeka)", "SNPMB (SNBP / SNBT)", "Cambridge / IB International Schools"),
            educationLevels = listOf("SD (Grades 1–6)", "SMP (Grades 7–9)", "SMA / SMK (Grades 10–12)", "Perguruan Tinggi (University)"),
            gradeYears = listOf("Kelas 1–6", "Kelas 7–9", "Kelas 10", "Kelas 11", "Kelas 12", "University"),
            standardizedExams = listOf("SNBT / UTBK", "Asesmen Nasional", "IGCSE / IB"),
            officialPortals = listOf("kemdikbud.go.id", "kurikulum.kemdikbud.go.id")
        ),
        CountryEducationProfile(
            countryCode = "ZA",
            countryName = "South Africa",
            regionDivisionLabel = "Province",
            regionsOrStates = listOf("Gauteng", "Western Cape", "KwaZulu-Natal", "Eastern Cape", "Free State", "Limpopo", "Mpumalanga", "North West", "Northern Cape"),
            curricula = listOf("National / Regional Curriculum", "Cambridge IGCSE", "Cambridge A Levels", "International Baccalaureate (IB)", "University / Higher Education"),
            boardsOrAuthorities = listOf("Department of Basic Education (CAPS / NSC Matric)", "IEB (Independent Examinations Board)", "Umalusi", "Cambridge International"),
            educationLevels = listOf("Foundation & Intermediate (Grades 1–6)", "Senior Phase (Grades 7–9)", "FET Phase / Matric (Grades 10–12)", "University / TVET"),
            gradeYears = listOf("Grade 1–6", "Grade 7–9", "Grade 10", "Grade 11", "Grade 12 (NSC Matric)", "University"),
            standardizedExams = listOf("NSC (National Senior Certificate)", "IEB Matric", "NBT"),
            officialPortals = listOf("education.gov.za", "ieb.co.za", "umalusi.org.za")
        ),
        CountryEducationProfile(
            countryCode = "OTHER",
            countryName = "Other Country / International",
            regionDivisionLabel = "State / Province / Region",
            regionsOrStates = listOf("Capital / Main Region", "Northern Region", "Southern Region", "Other / Custom"),
            curricula = CURRICULUM_NAMES,
            boardsOrAuthorities = listOf(
                "National Ministry of Education",
                "Cambridge Assessment International Education",
                "International Baccalaureate Organization (IBO)",
                "Pearson Edexcel / AQA",
                "College Board (AP)",
                "University / Self-Study"
            ),
            educationLevels = listOf(
                "Primary School", "Middle / Junior Secondary", "High School / Upper Secondary",
                "Pre-University / Sixth Form", "University / Undergraduate", "Graduate / Self-Learner"
            ),
            gradeYears = listOf(
                "Grade / Year 1–5", "Grade / Year 6–8", "Grade / Year 9", "Grade / Year 10",
                "Grade / Year 11", "Grade / Year 12 / 13", "Undergraduate", "Postgraduate / Self-Study"
            ),
            standardizedExams = listOf("National School Leaving Exam", "IGCSE / O-Levels", "A-Levels", "IB Diploma", "AP / SAT"),
            officialPortals = listOf("cambridgeinternational.org", "ibo.org", "unesco.org")
        )
    )

    val COUNTRY_NAMES: List<String> = COUNTRIES.map { it.countryName }

    fun findCountryProfile(countryName: String): CountryEducationProfile {
        val exact = COUNTRIES.firstOrNull { it.countryName.equals(countryName.trim(), ignoreCase = true) }
        if (exact != null) return exact
        val partial = COUNTRIES.firstOrNull {
            countryName.isNotBlank() && it.countryName.contains(countryName.trim(), ignoreCase = true)
        }
        return partial ?: COUNTRIES.last()
    }

    val EXTENDED_SUBJECT_OUTLINES: List<StudentSubjectOutline> = PakistanEducationCatalog.SUBJECT_OUTLINES + listOf(
        StudentSubjectOutline("Environmental Science", "Science", listOf("Ecosystems & Biodiversity", "Climate & Sustainability", "Energy Resources", "Pollution & Conservation")),
        StudentSubjectOutline("Data Science & AI", "Computer Science", listOf("Data Cleaning & Pandas", "Probability for Data", "Intro to Machine Learning", "Data Ethics")),
        StudentSubjectOutline("World History", "Languages & Humanities", listOf("Classical Civilizations", "Industrial Revolution", "20th Century Global Conflicts", "Decolonization")),
        StudentSubjectOutline("Civics & Government", "Commerce & Social", listOf("Constitutional Systems", "Branches of Government", "Human Rights & Law", "International Organizations")),
        StudentSubjectOutline("Psychology", "Commerce & Social", listOf("Research Methods", "Cognitive & Memory Processes", "Developmental Psychology", "Social Behavior")),
        StudentSubjectOutline("Foreign Languages", "Languages & Humanities", listOf("Core Grammar & Vocabulary", "Reading Comprehension", "Conversation & Listening", "Essay & Translation"))
    )

    val ALL_GLOBAL_SUBJECTS: List<String> = EXTENDED_SUBJECT_OUTLINES.map { it.subject }
}
