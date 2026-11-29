@echo off
setlocal
pushd "%~dp0"
if errorlevel 1 exit /b 1
if not exist target\billing-classes mkdir target\billing-classes
javac -encoding UTF-8 --release 21 -sourcepath src\main\java -d target\billing-classes src\main\java\org\example\billing\BillingMain.java
if errorlevel 1 goto failed
set "billingClassPath=target\billing-classes;src\main\resources"
if defined MIA_JDBC_JAR set "billingClassPath=%billingClassPath%;%MIA_JDBC_JAR%"
java -cp "%billingClassPath%" org.example.billing.BillingMain %*
set "billingExitCode=%errorlevel%"
popd
exit /b %billingExitCode%
:failed
echo Billing compilation failed. A JDK 21 or later is required.
popd
exit /b 1
