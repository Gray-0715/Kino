using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;

[assembly: AssemblyTitle("Kino")]
[assembly: AssemblyProduct("Kino")]
[assembly: AssemblyDescription("Kino — Offline Video Player")]
[assembly: AssemblyVersion("1.1.2.0")]
[assembly: AssemblyFileVersion("1.1.2.0")]

namespace KinoLauncher
{
    internal static class Program
    {
        private const int JNI_VERSION_1_8 = 0x00010008;
        private const int IDX_FIND_CLASS = 6;
        private const int IDX_EXCEPTION_OCCURRED = 15;
        private const int IDX_EXCEPTION_DESCRIBE = 16;
        private const int IDX_GET_STATIC_METHOD_ID = 113;
        private const int IDX_CALL_STATIC_VOID_METHOD_A = 143;
        private const int IDX_NEW_STRING = 163;
        private const int IDX_NEW_OBJECT_ARRAY = 172;
        private const int IDX_SET_OBJECT_ARRAY_ELEMENT = 174;
        private const int IDX_DESTROY_JAVA_VM = 3;

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern bool SetDllDirectoryW(string lpPathName);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern IntPtr LoadLibraryW(string lpFileName);

        [DllImport("kernel32.dll", CharSet = CharSet.Ansi, SetLastError = true)]
        private static extern IntPtr GetProcAddress(IntPtr hModule, string lpProcName);

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern int MessageBoxW(IntPtr hWnd, string text, string caption, uint type);

        [StructLayout(LayoutKind.Sequential)]
        private struct JavaVMOption
        {
            public IntPtr optionString;
            public IntPtr extraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct JavaVMInitArgs
        {
            public int version;
            public int nOptions;
            public IntPtr options;
            public byte ignoreUnrecognized;
        }

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate int CreateJvmFn(out IntPtr vm, out IntPtr env, ref JavaVMInitArgs args);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate IntPtr FindClassFn(IntPtr env, IntPtr nameUtf8);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate IntPtr ExceptionOccurredFn(IntPtr env);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate void ExceptionDescribeFn(IntPtr env);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate IntPtr GetStaticMethodIdFn(IntPtr env, IntPtr clazz, IntPtr nameUtf8, IntPtr sigUtf8);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate void CallStaticVoidMethodAFn(IntPtr env, IntPtr clazz, IntPtr methodId, IntPtr jvalues);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate IntPtr NewStringFn(IntPtr env, [MarshalAs(UnmanagedType.LPWStr)] string unicodeChars, int len);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate IntPtr NewObjectArrayFn(IntPtr env, int len, IntPtr elementClass, IntPtr initialElement);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate void SetObjectArrayElementFn(IntPtr env, IntPtr array, int index, IntPtr val);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate int DestroyJavaVmFn(IntPtr vm);

        private static T GetVTableFn<T>(IntPtr objPtr, int index) where T : class
        {
            IntPtr vtable = Marshal.ReadIntPtr(objPtr);
            IntPtr fnPtr = Marshal.ReadIntPtr(vtable, index * IntPtr.Size);
            return (T)(object)Marshal.GetDelegateForFunctionPointer(fnPtr, typeof(T));
        }

        private static IntPtr AllocUtf8(string s, List<IntPtr> toFree)
        {
            byte[] bytes = Encoding.UTF8.GetBytes(s);
            IntPtr ptr = Marshal.AllocHGlobal(bytes.Length + 1);
            Marshal.Copy(bytes, 0, ptr, bytes.Length);
            Marshal.WriteByte(ptr, bytes.Length, 0);
            toFree.Add(ptr);
            return ptr;
        }

        private static void ShowFatal(string message, bool quiet)
        {
            try { Console.Error.WriteLine("[KinoLauncher] " + message); } catch { }
            if (!quiet)
            {
                try { MessageBoxW(IntPtr.Zero, message, "Kino — Launch Error", 0x10); } catch { }
            }
        }

        [STAThread]
        private static int Main(string[] args)
        {
            long launchEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            bool quiet = false;
            foreach (string a in args)
            {
                if (a == "--smoke-test" || a == "--qa-screenshots") quiet = true;
            }

            string exePath = Assembly.GetExecutingAssembly().Location;
            string baseDir = Path.GetDirectoryName(exePath) ?? AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
            string appDir = Path.Combine(baseDir, "app");
            string rtBin = Path.Combine(baseDir, "runtime", "bin");
            string jvmDll = Path.Combine(rtBin, "server", "jvm.dll");

            if (!File.Exists(jvmDll))
            {
                ShowFatal("Bundled runtime not found at:\n" + jvmDll, quiet);
                return 2;
            }
            if (!Directory.Exists(appDir))
            {
                ShowFatal("Application libraries not found at:\n" + appDir, quiet);
                return 2;
            }

            // Ensure Windows resolves java.dll / jimage.dll / vcruntime from the bundled runtime regardless of PATH or Unicode chars.
            SetDllDirectoryW(rtBin);

            // Preload vcruntime/java dependencies from runtime\bin by full UTF-16 path so Windows never searches system PATH.
            string[] preloads = { "vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll", "jimage.dll", "java.dll" };
            foreach (string dll in preloads)
            {
                string full = Path.Combine(rtBin, dll);
                if (File.Exists(full)) LoadLibraryW(full);
            }

            IntPtr hJvm = LoadLibraryW(jvmDll);
            if (hJvm == IntPtr.Zero)
            {
                ShowFatal("Failed to load bundled JVM (" + Marshal.GetLastWin32Error() + "):\n" + jvmDll, quiet);
                return 3;
            }

            IntPtr pCreateJvm = GetProcAddress(hJvm, "JNI_CreateJavaVM");
            if (pCreateJvm == IntPtr.Zero)
            {
                ShowFatal("JNI_CreateJavaVM entry point missing in bundled jvm.dll.", quiet);
                return 4;
            }

            // Read authoritative classpath & main class from app\Kino.cfg so leftover JARs from previous
            // versions can NEVER shadow the newly installed build. Fall back to *.jar only if Kino.cfg is absent.
            string cfgPath = Path.Combine(appDir, "Kino.cfg");
            string mainClassDot = "com.kino.desktop.MainKt";
            string appVersion = "1.1.2";
            var cfgClasspath = new List<string>();
            var cfgJavaOpts = new List<string>();
            if (File.Exists(cfgPath))
            {
                foreach (string rawLine in File.ReadAllLines(cfgPath, Encoding.UTF8))
                {
                    string line = rawLine.Trim();
                    if (line.StartsWith("app.classpath=", StringComparison.Ordinal))
                    {
                        string val = line.Substring("app.classpath=".Length).Replace("$APPDIR", appDir);
                        if (File.Exists(val)) cfgClasspath.Add(val);
                    }
                    else if (line.StartsWith("app.mainclass=", StringComparison.Ordinal))
                    {
                        string val = line.Substring("app.mainclass=".Length).Trim();
                        if (!string.IsNullOrEmpty(val)) mainClassDot = val;
                    }
                    else if (line.StartsWith("java-options=", StringComparison.Ordinal))
                    {
                        string opt = line.Substring("java-options=".Length).Replace("$APPDIR", appDir);
                        if (opt.StartsWith("-Djpackage.app-version=", StringComparison.Ordinal))
                        {
                            appVersion = opt.Substring("-Djpackage.app-version=".Length).Trim();
                        }
                        else if (!string.IsNullOrEmpty(opt))
                        {
                            cfgJavaOpts.Add(opt);
                        }
                    }
                }
            }

            string classpath;
            if (cfgClasspath.Count > 0)
            {
                classpath = string.Join(";", cfgClasspath);
            }
            else
            {
                string[] jars = Directory.GetFiles(appDir, "*.jar");
                Array.Sort(jars, StringComparer.OrdinalIgnoreCase);
                classpath = string.Join(";", jars);
            }

            var jvmOpts = new List<string>
            {
                "-Djava.class.path=" + classpath,
                "-Djpackage.app-version=" + appVersion,
                "-Djpackage.app-path=" + exePath,
                "-Dkino.launch.epochMs=" + launchEpochMs,
                "-Dcompose.application.resources.dir=" + Path.Combine(appDir, "resources"),
                "-Dcompose.application.configure.swing.globals=true",
                "-Dsun.java2d.uiScale.enabled=true",
                "-Dskiko.library.path=" + appDir,
                "-Dsun.jnu.encoding=UTF-8",
                "-Dfile.encoding=UTF-8"
            };
            foreach (string opt in cfgJavaOpts)
            {
                if (!jvmOpts.Contains(opt)) jvmOpts.Add(opt);
            }

            string extraOpts = Environment.GetEnvironmentVariable("KINO_JVM_OPTS");
            if (!string.IsNullOrWhiteSpace(extraOpts))
            {
                foreach (string tok in extraOpts.Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries))
                {
                    jvmOpts.Add(tok);
                }
            }

            var allocs = new List<IntPtr>();
            IntPtr vm = IntPtr.Zero;
            IntPtr env = IntPtr.Zero;
            try
            {
                int optSize = Marshal.SizeOf(typeof(JavaVMOption));
                IntPtr optBuf = Marshal.AllocHGlobal(optSize * jvmOpts.Count);
                allocs.Add(optBuf);
                for (int i = 0; i < jvmOpts.Count; i++)
                {
                    var opt = new JavaVMOption
                    {
                        optionString = AllocUtf8(jvmOpts[i], allocs),
                        extraInfo = IntPtr.Zero
                    };
                    Marshal.StructureToPtr(opt, IntPtr.Add(optBuf, i * optSize), false);
                }

                var initArgs = new JavaVMInitArgs
                {
                    version = JNI_VERSION_1_8,
                    nOptions = jvmOpts.Count,
                    options = optBuf,
                    ignoreUnrecognized = 1
                };

                var createJvm = (CreateJvmFn)Marshal.GetDelegateForFunctionPointer(pCreateJvm, typeof(CreateJvmFn));
                int rc = createJvm(out vm, out env, ref initArgs);
                if (rc != 0 || vm == IntPtr.Zero || env == IntPtr.Zero)
                {
                    ShowFatal("Failed to start bundled Java VM (error " + rc + ").", quiet);
                    return 5;
                }

                var findClass = GetVTableFn<FindClassFn>(env, IDX_FIND_CLASS);
                var getStaticMethod = GetVTableFn<GetStaticMethodIdFn>(env, IDX_GET_STATIC_METHOD_ID);
                var callStaticVoidA = GetVTableFn<CallStaticVoidMethodAFn>(env, IDX_CALL_STATIC_VOID_METHOD_A);
                var newString = GetVTableFn<NewStringFn>(env, IDX_NEW_STRING);
                var newObjectArray = GetVTableFn<NewObjectArrayFn>(env, IDX_NEW_OBJECT_ARRAY);
                var setObjectArrayElement = GetVTableFn<SetObjectArrayElementFn>(env, IDX_SET_OBJECT_ARRAY_ELEMENT);
                var exceptionOccurred = GetVTableFn<ExceptionOccurredFn>(env, IDX_EXCEPTION_OCCURRED);
                var exceptionDescribe = GetVTableFn<ExceptionDescribeFn>(env, IDX_EXCEPTION_DESCRIBE);

                IntPtr mainClass = findClass(env, AllocUtf8(mainClassDot.Replace('.', '/'), allocs));
                if (mainClass == IntPtr.Zero)
                {
                    exceptionDescribe(env);
                    ShowFatal("Could not locate Kino entry point (com.kino.desktop.MainKt).", quiet);
                    return 6;
                }

                IntPtr mainMethod = getStaticMethod(
                    env,
                    mainClass,
                    AllocUtf8("main", allocs),
                    AllocUtf8("([Ljava/lang/String;)V", allocs)
                );
                if (mainMethod == IntPtr.Zero)
                {
                    exceptionDescribe(env);
                    ShowFatal("Could not locate Kino main(String[]) method.", quiet);
                    return 7;
                }

                IntPtr stringClass = findClass(env, AllocUtf8("java/lang/String", allocs));
                IntPtr jArgs = newObjectArray(env, args.Length, stringClass, IntPtr.Zero);
                for (int i = 0; i < args.Length; i++)
                {
                    string arg = args[i] ?? string.Empty;
                    IntPtr jStr = newString(env, arg, arg.Length);
                    setObjectArrayElement(env, jArgs, i, jStr);
                }

                IntPtr jval = Marshal.AllocHGlobal(IntPtr.Size);
                allocs.Add(jval);
                Marshal.WriteIntPtr(jval, jArgs);

                callStaticVoidA(env, mainClass, mainMethod, jval);

                bool hasException = exceptionOccurred(env) != IntPtr.Zero;
                if (hasException)
                {
                    exceptionDescribe(env);
                }

                var destroyVm = GetVTableFn<DestroyJavaVmFn>(vm, IDX_DESTROY_JAVA_VM);
                destroyVm(vm);
                return hasException ? 8 : 0;
            }
            finally
            {
                foreach (IntPtr p in allocs)
                {
                    Marshal.FreeHGlobal(p);
                }
            }
        }
    }
}
