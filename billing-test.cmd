@echo off
setlocal
pushd "%~dp0"
if errorlevel 1 exit /b 1
if not exist target\billing-classes mkdir target\billing-classes
javac -encoding UTF-8 --release 21 -sourcepath "src\main\java;src\test\java" -d target\billing-classes src\test\java\org\example\billing\FeeCalculatorTest.java src\test\java\org\example\simulation\BillingIntegrationTest.java
if errorlevel 1 goto failed
set "billingClassPath=target\billing-classes;src\main\resources"
java -cp "%billingClassPath%" org.example.billing.FeeCalculatorTest
if errorlevel 1 goto failed
if not "%~1"=="--mysql" goto done
if not defined MIA_JDBC_JAR goto missing_driver
set "billingClassPath=%billingClassPath%;%MIA_JDBC_JAR%"
java -cp "%billingClassPath%" org.example.simulation.BillingIntegrationTest
if errorlevel 1 goto failed
:done
popd
exit /b 0
:missing_driver
echo Set MIA_JDBC_JAR to the MySQL Connector/J jar for integration tests.
:failed
popd
exit /b 1
