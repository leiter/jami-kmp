// Spike: does a plugin-enabled iOS daemon load a plugin from a folder inside the app,
// without installing a .jpl? Usage: plugin_spike <dataDir> <pluginRootDir>
#include <TargetConditionals.h>
#include <jami.h>
#include <configurationmanager_interface.h>
#include <plugin_manager_interface.h>
#include <iostream>

int main(int argc, char** argv)
{
    setvbuf(stdout, nullptr, _IONBF, 0);
    if (argc < 3) { std::cerr << "usage: plugin_spike <dataDir> <pluginRootDir>\n"; return 2; }
    const std::string dataDir = argv[1], root = argv[2];

    std::map<std::string, std::shared_ptr<libjami::CallbackWrapperBase>> handlers;
    handlers.insert(libjami::exportable_callback<libjami::ConfigurationSignal::GetAppDataPath>(
        [&](const std::string&, std::vector<std::string>* paths) { paths->push_back(dataDir); }));
    handlers.insert(libjami::exportable_callback<libjami::ConfigurationSignal::GetDeviceName>(
        [](std::vector<std::string>* names) { names->push_back("spike"); }));
    libjami::registerSignalHandlers(handlers);

    if (!libjami::init(libjami::InitFlag(libjami::LIBJAMI_FLAG_DEBUG | libjami::LIBJAMI_FLAG_CONSOLE_LOG))) {
        std::cerr << "SPIKE init failed\n"; return 1;
    }
    if (!libjami::start()) { std::cerr << "SPIKE start failed\n"; return 1; }
    if (argc > 3 && std::string(argv[3]) == "check") {
        for (auto& p : libjami::getLoadedPlugins()) std::cout << "SPIKE second run loaded: " << p << std::endl;
        for (auto& h : libjami::getChatHandlers()) std::cout << "SPIKE second run chatHandler " << libjami::getChatHandlerDetails(h)["name"] << std::endl;
        for (auto& [k, v] : libjami::getPluginPreferencesValues(root, "")) std::cout << "SPIKE second run prefValue " << k << "=" << v << std::endl;
        libjami::fini();
        return 0;
    }

    libjami::setPluginsEnabled(true);
    std::cout << "SPIKE pluginsEnabled=" << libjami::getPluginsEnabled() << "\n";

    auto details = libjami::getPluginDetails(root);
    std::cout << "SPIKE details:";
    for (auto& [k, v] : details) std::cout << " " << k << "=" << v << ";";
    std::cout << "\n";

    bool loaded = libjami::loadPlugin(root);
    std::cout << "SPIKE loadPlugin=" << loaded << "\n";
    for (auto& p : libjami::getLoadedPlugins()) std::cout << "SPIKE loaded: " << p << "\n";
    for (auto& h : libjami::getChatHandlers()) {
        std::cout << "SPIKE chatHandler " << h << ":";
        for (auto& [k, v] : libjami::getChatHandlerDetails(h)) std::cout << " " << k << "=" << v << ";";
        std::cout << "\n";
    }
    for (auto& h : libjami::getCallMediaHandlers()) std::cout << "SPIKE mediaHandler " << h << "\n";
    for (auto& pref : libjami::getPluginPreferences(root, "")) {
        std::cout << "SPIKE pref:";
        for (auto& [k, v] : pref) std::cout << " " << k << "=" << v << ";";
        std::cout << "\n";
    }
    // "keep": leave the plugin loaded for a second run with "check".
    std::cout << "SPIKE setPref=" << libjami::setPluginPreference(root, "", "answer", "spike answer") << "\n";
    for (auto& [k, v] : libjami::getPluginPreferencesValues(root, "")) std::cout << "SPIKE prefValue " << k << "=" << v << "\n";
    if (argc <= 3) std::cout << "SPIKE unloadPlugin=" << libjami::unloadPlugin(root) << "\n";
    libjami::fini();
    std::cout << "SPIKE done\n";
    return loaded ? 0 : 1;
}
