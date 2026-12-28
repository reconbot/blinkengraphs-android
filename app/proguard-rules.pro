# The debug report writes readings out by reflection (lookups/Outline.kt): without these their fields come out as a, b and c, or not at all.
-keepnames class app.blinkengraphs.lookups.**, app.blinkengraphs.core.**, app.blinkengraphs.LookupStore$**, app.blinkengraphs.SpeedTest$**
-keepclassmembers class app.blinkengraphs.lookups.**, app.blinkengraphs.core.**, app.blinkengraphs.LookupStore$**, app.blinkengraphs.SpeedTest$** { !static <fields>; }
